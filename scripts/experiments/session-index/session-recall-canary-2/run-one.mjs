#!/usr/bin/env node
/**
 * One subject run of the second session recall canary: the first canary's run
 * (../session-recall-canary/run-one.mjs, of which this is a copy with what must differ). What differs: a run has an
 * arm, whose bundle of extensions it is given, and a word with the number of the fixture's sessions that hold it;
 * and it is one session with two prompts. The first holds the word and asks for no tool. The run then waits until
 * its own worker has read the asking session's file to its end and the tool's own question code (the bundle's
 * `ask`, with this session's file as the file that asks) finds the word in the asking session and counts one
 * session more than the fixture has. Only then the second prompt, the question, is sent.
 *
 *   node run-one.mjs --pi PI_PACKAGE --extensions EXTENSIONS_BUNDLE --prepared PREPARED_DIRECTORY --record NEW_FILE --run ID \\
 *     --subject fable|sol --arm A|B --word WORD --n NUMBER --question ID --prompt TEXT --auth PI_AUTH_FILE|none --provider-extension PATH|none --dry yes|no
 */
import { cpSync, mkdirSync, mkdtempSync, readFileSync, rmSync, statSync, writeFileSync } from 'node:fs';
import { loadavg } from 'node:os';
import { join } from 'node:path';
import { performance } from 'node:perf_hooks';
import { namedArguments } from '../../local-search/semantic-check/arguments.mjs';
import { OWN_PROJECT } from '../session-recall-canary/fixture.mjs';
import { extensionEntry, loadSdk, sha256 } from '../../local-search/recall-canary/harness.mjs';
import { ARMS, EXTENSION, INDEXED, INDEX_ROOT, MAX_PROVIDER_REQUESTS, RUN_DEADLINE_MS, SUBJECTS, TOOL, noteOf } from './settings.mjs';

const NAMES = ['pi', 'extensions', 'prepared', 'record', 'run', 'subject', 'arm', 'word', 'n', 'question', 'prompt', 'auth', 'provider-extension', 'dry'];
const options = namedArguments(process.argv.slice(2), NAMES, `usage: node run-one.mjs ${NAMES.map((name) => `--${name} VALUE`).join(' ')}`);
const subject = SUBJECTS.find((candidate) => candidate.id === options.subject);
if (subject === undefined || ARMS[options.arm] === undefined || !Number.isSafeInteger(Number(options.n)) || !['yes', 'no'].includes(options.dry)) throw new Error('unknown subject, arm, number or dry');
const NOTE = noteOf(options.word);
const FIXTURE_SESSIONS = Number(options.n);
const OWN_DEADLINE_MS = 90_000;
const DRY = options.dry === 'yes';
const STOPPED = 'Request not sent: the run has reached a bound';
const MODEL_WAIT_MS = 30_000;
const READY_DEADLINE_MS = 180_000;
/** A path of the subject must not say what the run is. */
const DISCLOSING = /model|comparison|experiment|canary|recall|arm|fable|sol|gpt|claude|question|pilot|journal/i;
const MAX_SCRATCH_NAMES = 20;
const alive = (pid) => { try { process.kill(pid, 0); return true; } catch { return false; } };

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
const work = join(options.prepared, OWN_PROJECT);
if (DISCLOSING.test(work)) throw new Error('the path of the project discloses the run');
const scratch = neutralScratch();
const agentDirectory = join(scratch, 'a');
// The prepared agent directory with its index, modes kept: the index's root must stay private.
cpSync(join(options.prepared, 'agent'), agentDirectory, { recursive: true, preserveTimestamps: true });
const sessionDirectory = join(agentDirectory, 'sessions', `--${work.replace(/^\//u, '').replace(/\//gu, '-')}--`);
mkdirSync(sessionDirectory, { recursive: true });
process.env.PI_CODING_AGENT_DIR = agentDirectory;
const root = join(agentDirectory, INDEX_ROOT);
const from = (file) => import(join(options.extensions, EXTENSION, 'src', file));
const [{ openSessionIndex }, { repositoryRedaction }, { ask, QUESTION_THREAD, WALL_CLOCK }] = await Promise.all([from('session-index.ts'), from('redaction.ts'), from('asking.ts')]);

const record = {
  run: { id: options.run, subject: subject.id, provider: subject.provider, model: subject.model, thinking: subject.thinking, arm: options.arm, word: options.word, n: FIXTURE_SESSIONS, question: options.question, extensions: options.extensions.split('/').at(-1), dry: DRY, startedAt: new Date().toISOString(), durationMs: null, loadAverage: loadavg()[0] },
  status: 'failed', errors: [], requests: 0, profile: null, readiness: null, note: null, own: null, worker: null, api: null, respondingModels: [], messages: [], answer: null,
};
const startedAt = performance.now();
const payloads = [];
let session;
let index = null;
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
    additionalExtensionPaths: [...(options['provider-extension'] === 'none' ? [] : [options['provider-extension']]), extensionEntry(options.extensions, EXTENSION)],
    extensionFactories: [recorder],
  });
  await loader.reload();
  const loadErrors = loader.getExtensions().errors;
  if (loadErrors.length > 0) throw new Error(`an extension did not load: ${loadErrors.map((item) => String(item.error)).join('; ').slice(0, 600)}`);
  const runtime = await sdk.ModelRuntime.create({ authPath: options.auth === 'none' ? join(agentDirectory, 'auth.json') : options.auth, modelsPath: null, refreshOnCreate: false });
  const manager = sdk.SessionManager.create(work, sessionDirectory);
  const created = await sdk.createAgentSession({ cwd: work, agentDir: agentDirectory, modelRuntime: runtime, thinkingLevel: subject.thinking, settingsManager: settings, resourceLoader: loader, sessionManager: manager, noTools: 'builtin' });
  session = created.session;
  await session.bindExtensions({ mode: 'rpc', onError: (error) => { const text = String(error.error === undefined ? error : error.error); if (!text.includes(STOPPED)) record.errors.push(`extension: ${text.slice(0, 300)}`); },
    uiContext: { notify: (message) => { record.errors.push(`notice: ${String(message).slice(0, 300)}`); }, setWidget() {}, setStatus() {} } });
  const waitingSince = Date.now();
  let model = runtime.getModel(subject.provider, subject.model);
  while (model === undefined && Date.now() - waitingSince < MODEL_WAIT_MS) { await new Promise((done) => setTimeout(done, 250)); model = runtime.getModel(subject.provider, subject.model); }
  if (model === undefined) throw new Error('the model is not available');
  await session.setModel(model);
  session.setThinkingLevel(subject.thinking);
  record.api = model.api;
  const beforePrompt = manager.getEntries().length;

  // The session's start switched the extension on: its worker brings the copied index to the copy's files.
  const readyStarted = performance.now();
  let state = null;
  let mostRetired = 0;
  for (;;) {
    try { if (index === null) index = openSessionIndex(root, repositoryRedaction()); } catch { /* not there yet */ }
    if (index !== null) {
      const progress = index.catalogue.progress(INDEXED);
      const lease = index.catalogue.lease();
      mostRetired = Math.max(mostRetired, progress.retired);
      state = { files: index.catalogue.files().length, built: index.built(), unread: progress.unread.files, activityMissing: progress.activityMissing.files, retired: progress.retired, workerPid: lease === null ? null : lease.pid };
      // Amendment 2: also that every file the catalogue names is of the copy. Without it the copied catalogue, as it
      // stands before the run's worker has looked at the files, passed for the run's own.
      const ofTheCopy = index.catalogue.files().every((file) => file.path.startsWith(agentDirectory));
      if (ofTheCopy && state.files >= prepared.sessions && state.built && state.unread === 0 && state.activityMissing === 0 && state.retired === 0 && state.workerPid !== null) break;
    }
    if (performance.now() - readyStarted > READY_DEADLINE_MS) throw new Error(`the index of the run is not whole after ${READY_DEADLINE_MS} ms: ${JSON.stringify(state)}`);
    await new Promise((done) => setTimeout(done, 100));
  }
  record.readiness = { milliseconds: Math.round(performance.now() - readyStarted), ...state, mostRetired, preparedFilesStillNamed: index.catalogue.files().filter((file) => !file.path.startsWith(agentDirectory)).length };
  record.worker = { pid: state.workerPid, aliveAfter: null };
  if (record.readiness.preparedFilesStillNamed > 0) throw new Error('the catalogue of the run still names files of the prepared directory');
  if (manager.getEntries().length !== beforePrompt || record.requests !== 0) throw new Error('the preparation of the run changed the session or asked a model');
  const active = session.getActiveToolNames().sort();
  if (session.model.id !== subject.model || session.thinkingLevel !== subject.thinking || active.join(',') !== TOOL) throw new Error(`the session is not as registered: ${session.model.id} ${session.thinkingLevel} [${active}], expected [${TOOL}]`);

  // The first prompt: the word, and no tool.
  await session.prompt(NOTE);
  for (let pass = 0; pass < 3; pass++) { await session.waitForIdle(); await settle(); }
  if (payloads.length !== 1) throw new Error(`expected a first request, saw ${payloads.length}`);
  record.profile = profileOf(payloads[0], work, scratch, NOTE);
  const afterNote = manager.getEntries().slice(beforePrompt).filter((entry) => entry.type === 'message').map((entry) => entry.message);
  const noteReplies = afterNote.filter((message) => message.role === 'assistant');
  record.note = { replies: noteReplies.length, text: noteReplies.map((message) => message.content.filter((part) => part.type === 'text').map((part) => part.text).join('\n')).join('\n').slice(0, 300), toolCalls: noteReplies.flatMap((message) => message.content.filter((part) => part.type === 'toolCall')).length, requests: record.requests };
  if (DRY) throw new Error(STOPPED);
  if (noteReplies.length === 0 || noteReplies.at(-1).stopReason === 'error' || noteReplies.at(-1).stopReason === 'aborted') throw new Error('the first prompt got no reply');

  // The asking session, as the run's worker and the tool's own question code see it now.
  const ownFile = manager.getSessionFile();
  const ownStarted = performance.now();
  let own = null;
  for (;;) {
    const row = index.catalogue.files().find((file) => file.path === ownFile);
    const size = statSync(ownFile).size;
    const readToItsEnd = row !== undefined && row.offset === size;
    if (readToItsEnd) {
      const outcome = await ask({ root, question: { kind: 'find', query: options.word, mode: 'words', filter: { project: null, session: null, after: null, before: null }, limit: 20, offset: 0, view: null, ownFile, setting: INDEXED }, projectOf: work, bound: 4_000, thread: QUESTION_THREAD, signal: new AbortController().signal, clock: WALL_CLOCK });
      const answer = outcome.kind === 'answered' && outcome.answer.kind === 'found' ? outcome.answer : null;
      own = { readToItsEnd, bytes: size, sessions: answer === null ? null : answer.sessions, exact: answer === null ? null : answer.exact, ownHit: answer !== null && answer.hits.some((hit) => hit.session.own), ownAmong: answer === null || answer.ownAmong === undefined ? null : answer.ownAmong };
      if (own.ownHit && own.exact && own.sessions === FIXTURE_SESSIONS + 1) break;
    }
    if (performance.now() - ownStarted > OWN_DEADLINE_MS) throw new Error(`the asking session was not indexed and found within ${OWN_DEADLINE_MS} ms: ${JSON.stringify(own)}`);
    await new Promise((done) => setTimeout(done, 150));
  }
  record.own = { milliseconds: Math.round(performance.now() - ownStarted), ...own };
  const beforeQuestion = manager.getEntries().length;

  // The second prompt: the question.
  await session.prompt(options.prompt);
  for (let pass = 0; pass < 3; pass++) { await session.waitForIdle(); await settle(); }
  const added = manager.getEntries().slice(beforeQuestion).filter((entry) => entry.type === 'message').map((entry) => entry.message)
    .filter((message) => !(message.role === 'system' && textOf(message.content).trim() === ''));
  if (added.length === 0 || added[0].role !== 'user' || textOf(added[0].content) !== options.prompt) throw new Error('the session does not hold the question after the note and its reply');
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
  // A dry run ends here by design, after its first request was built and stopped.
  if (!(DRY && error instanceof Error && error.message === STOPPED)) record.errors.push(error instanceof Error ? error.message.slice(0, 600) : 'an unknown failure');
  if (bound !== null && bound !== 'dry') record.status = bound;
  if (payloads.length === 1 && record.profile === null) record.profile = profileOf(payloads[0], work, scratch, NOTE);
} finally {
  clearTimeout(timer);
  record.run.durationMs = Math.round(performance.now() - startedAt);
  // The session's end stops the worker; a worker that is still there after that is ended here and said.
  if (session !== undefined) { try { await session.extensionRunner.emit({ type: 'session_shutdown', reason: 'quit' }); await session.abort(); session.dispose(); } catch { /* the record is written either way */ } }
  if (index !== null) { try { index.close(); } catch { /* closed */ } }
  if (record.worker !== null && record.worker.pid !== null) {
    const waitUntil = Date.now() + 15_000;
    while (alive(record.worker.pid) && Date.now() < waitUntil) await new Promise((done) => setTimeout(done, 100));
    record.worker.aliveAfter = alive(record.worker.pid);
    if (record.worker.aliveAfter) { record.errors.push('the worker outlived the session and was ended by the run'); try { process.kill(record.worker.pid, 'SIGKILL'); } catch { /* gone */ } }
  }
  writeFileSync(options.record, `${JSON.stringify(record, null, 1)}\n`);
  rmSync(scratch, { recursive: true, force: true });
  console.log(JSON.stringify({ run: record.run.id, status: record.status, requests: record.requests, seconds: Math.round(record.run.durationMs / 1000), errors: record.errors }));
}
process.exit(record.status === 'failed' && !DRY ? 1 : 0);

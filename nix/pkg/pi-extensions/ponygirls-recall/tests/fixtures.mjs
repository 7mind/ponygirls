// What the tests of recall share: scratch directories, scripted sources with a clock a test moves, and a real Pi
// session with the three real extensions and a scripted model.
import assert from 'node:assert/strict';
import { mkdirSync, mkdtempSync, rmSync } from 'node:fs';
import { join, resolve } from 'node:path';
import * as sdk from '@earendil-works/pi-coding-agent';
import { createAssistantMessageEventStream, getCurrentTools } from '@earendil-works/pi-ai';
import { resolveProject } from '../../ponygirls-inbox/src/project.ts';
import { journalDirectory, journalIn } from '../../ponygirls-historian/tests/recall-fixtures.mjs';
import { assistant, usage } from '../../ponygirls-context-archive/tests/fixtures.mjs';

/** A directory under the user's runtime directory that is removed when the test ends. */
export function scratch(t, name) {
  const runtime = process.env.XDG_RUNTIME_DIR;
  assert.ok(runtime !== undefined && runtime !== '', 'the tests keep their fixtures under XDG_RUNTIME_DIR');
  const directory = mkdtempSync(join(runtime, `recall-${name}-`));
  t.after(() => rmSync(directory, { recursive: true, force: true }));
  return directory;
}

/** A deterministic stream of numbers (mulberry32). */
export class Random {
  #state;
  constructor(seed) { this.#state = seed >>> 0; }
  /** A whole number from 0 up to, not including, `bound`. */
  below(bound) {
    this.#state = (this.#state + 0x6d2b79f5) >>> 0;
    let mixed = this.#state;
    mixed = Math.imul(mixed ^ (mixed >>> 15), mixed | 1);
    mixed ^= mixed + Math.imul(mixed ^ (mixed >>> 7), mixed | 61);
    return Math.floor((((mixed ^ (mixed >>> 14)) >>> 0) / 0x1_0000_0000) * bound);
  }
  pick(items) { return items[this.below(items.length)]; }
}

/**
 * The timers of a call on a clock that only a test moves: `advance` runs what falls due, in the order of its time.
 * `time` is the clock that measures; the time of day is `dayOffset` ahead of it, and a test steps it by moving that.
 */
export function manualTimers() {
  const pending = [];
  const timers = {
    time: 0,
    dayOffset: 0,
    now: () => timers.dayOffset + timers.time,
    elapsed: () => timers.time,
    after(ms, run) {
      const timer = { at: timers.time + ms, run };
      pending.push(timer);
      return () => { const index = pending.indexOf(timer); if (index >= 0) pending.splice(index, 1); };
    },
    /** How many timers are waiting. */
    waiting: () => pending.length,
    async advance(ms) {
      const end = timers.time + ms;
      for (;;) {
        await settled();
        const due = pending.filter(timer => timer.at <= end).sort((a, b) => a.at - b.at)[0];
        if (due === undefined) break;
        pending.splice(pending.indexOf(due), 1);
        timers.time = due.at;
        due.run();
      }
      timers.time = end;
      await settled();
    },
  };
  return timers;
}
/** Lets every promise that can settle now settle. */
export async function settled() {
  for (let turn = 0; turn < 20; turn++) await Promise.resolve();
  await new Promise(resolveNow => setImmediate(resolveNow));
}

/** What a promise came to, which must have settled by now: a call that is still out is a failure of the test, not a wait. */
export async function finished(promise) {
  const pending = Symbol('pending');
  let state = pending;
  promise.then(value => { state = { value }; }, error => { state = { error }; });
  await settled();
  assert.notEqual(state, pending, 'the call has not ended');
  if ('error' in state) throw state.error;
  return state.value;
}

const ALL_MODES = { lexical: 'own-lexical', semantic: 'own-semantic', hybrid: 'own-hybrid', literal: 'own-literal' };
/**
 * A source whose tool a test scripts. Its tool answers with JSON `{hits: [{what, excerpt}], total}`; an answer that
 * is no such JSON is unreadable. A hit is read with the tool and the hit's `what`.
 */
export function scriptedSource(id, overrides = {}) {
  const tool = `${id}_tool`;
  return {
    id, title: `Title of ${id}`, holds: `what ${id} holds`, place: 'local', tools: [tool], offered: `${id} offers it while it is switched on`,
    abilities: { modes: ALL_MODES, project: true, dates: true, longestQuery: null }, ownMode: 'own-default',
    plan: query => ({ kind: 'call', call: { tool, args: { ...query } }, searched: `everything of ${id} (${query.scope})` }),
    read(outcome) {
      if (outcome.isError) return { kind: 'failed', reason: outcome.text };
      let answer;
      try { answer = JSON.parse(outcome.text); } catch { return { kind: 'unreadable' }; }
      if (!Array.isArray(answer.hits)) return { kind: 'unreadable' };
      return { kind: 'hits', total: answer.total, partial: answer.partial === undefined ? null : answer.partial,
        hits: answer.hits.map(hit => ({ what: hit.what, excerpt: hit.excerpt, read: { tool, args: { read: hit.what } } })) };
    },
    ...overrides,
  };
}
/** The text of a scripted tool's answer with `count` hits named after `id`. */
export function hitsOf(id, count, total = count) {
  return JSON.stringify({ total, hits: Array.from({ length: count }, (_unused, index) => ({ what: `${id} hit ${index + 1}`, excerpt: `excerpt ${index + 1} of ${id}` })) });
}

/**
 * The tools of a session as a test scripts them. `tools` maps a tool's name to `{exposure, active, answer}`, where
 * `answer(args, signal)` gives the text of its outcome, or throws; `calls` lists every execution in order.
 */
export function scriptedHost(tools) {
  const calls = [];
  return {
    calls,
    registered: () => Object.entries(tools).map(([name, tool]) => ({ name, exposure: tool.exposure ?? 'direct' })),
    active: () => Object.entries(tools).filter(([, tool]) => tool.active !== false).map(([name]) => name),
    async execute(tool, args, signal) {
      calls.push({ tool, args, signal });
      const outcome = await tools[tool].answer(args, signal);
      return typeof outcome === 'string' ? { text: outcome, isError: false } : outcome;
    },
  };
}
/** The project of the session of a scripted call: a worktree of a repository whose main checkout is elsewhere. */
export const SESSION_PROJECT = { directory: '/fixture/worktrees/recall-fixture-1', repository: { kind: 'named', name: 'recall-fixture', root: '/fixture/checkouts/recall-fixture' } };
/** A query with nothing chosen. */
export const plainQuery = overrides => ({ query: 'gateway restart', sources: null, scope: 'project', project: SESSION_PROJECT, after: null, before: null, mode: null, limit: 3, ...overrides });
/** The two sources of unit R1, which a session has without any server. */
export const LOCAL_SOURCES = ['historian', 'archive'];
/** A model's call of recall narrowed to the local sources unless it names its own; any other call as it is. */
export const localSources = call => call.name !== 'recall' || call.arguments.sources !== undefined ? call : { ...call, arguments: { sources: LOCAL_SOURCES, ...call.arguments } };
export const NEVER = new AbortController().signal;

/** Where the three extensions are loaded from: the packaged tree where a check names it, else this repository's. */
const EXTENSIONS = process.env.PI_RECALL_EXTENSIONS ?? resolve(import.meta.dirname, '../..');
export const EXTENSION_NAMES = ['ponygirls-historian', 'ponygirls-context-archive', 'ponygirls-recall'];

/**
 * A real Pi session in a project of its own, with the Historian, the context archive and recall loaded as pi loads
 * them, and a model that answers with the replies a test queued. `prepare(agentDir, cwd)` runs before the session
 * exists; `history(manager)` fills the session before pi opens it. `seen` lists every tool call that the `tool_call`
 * handler of another extension saw: its tool, its id, its parent's id and its input; `onToolCall` is what that
 * handler answers. `beside` are further extensions, as factories. `sessionsIn(directory, agentDir)` is where the
 * session's own file is kept: by default outside the agent directory, where nothing that reads session files finds it.
 */
export async function realSession(t, { prepare = () => null, history = () => null, extensions = EXTENSION_NAMES, onToolCall = () => undefined, beside = [], sessionsIn = directory => join(directory, 'sessions') }) {
  const directory = scratch(t, 'session');
  const agentDir = join(directory, 'agent'), cwd = join(directory, 'project');
  mkdirSync(agentDir); mkdirSync(cwd);
  const prepared = prepare(agentDir, cwd);
  const previous = process.env.PI_CODING_AGENT_DIR; process.env.PI_CODING_AGENT_DIR = agentDir;
  const seen = [];
  const settings = sdk.SettingsManager.inMemory({ compaction: { enabled: false }, retry: { enabled: false } });
  const loader = new sdk.DefaultResourceLoader({ cwd, agentDir, settingsManager: settings,
    additionalExtensionPaths: extensions.map(name => join(EXTENSIONS, name)),
    extensionFactories: [pi => pi.on('tool_call', event => {
      seen.push({ tool: event.toolName, id: event.toolCallId, parent: event.parentToolCallId, input: structuredClone(event.input) });
      return onToolCall(event);
    }), ...beside],
    noSkills: true, noThemes: true, noContextFiles: true, noPromptTemplates: true });
  await loader.reload(); assert.deepEqual(loader.getExtensions().errors, []);
  const runtime = await sdk.ModelRuntime.create({ authPath: join(agentDir, 'auth.json'), modelsPath: null, refreshOnCreate: false });
  // `requests` are the messages of each request to the provider, as the provider got them.
  const replies = [], declared = [], requests = [];
  let clock = 0;
  const scripted = { id: 'scripted', name: 'Scripted', reasoning: false, input: ['text'], cost: { input: 0, output: 0, cacheRead: 0, cacheWrite: 0 }, contextWindow: ARCHIVING_CONTEXT_WINDOW, maxTokens: 1000 };
  const answering = next => (model, context, options) => {
    const stream = createAssistantMessageEventStream();
    const content = next(context);
    queueMicrotask(() => {
      clock = Math.max(Date.now(), clock + 1);
      const message = { role: 'assistant', content, api: model.api, provider: model.provider, model: model.id, usage,
        stopReason: options.signal.aborted ? 'aborted' : content.some(part => part.type === 'toolCall') ? 'toolUse' : 'stop', timestamp: clock };
      const input = context.messages.reduce((sum, each) => sum + sdk.estimateTokens(each), 0), output = sdk.estimateTokens(message);
      message.usage = { ...usage, input, output, totalTokens: input + output };
      stream.push({ type: 'start', partial: message }); stream.push({ type: 'done', reason: message.stopReason, message }); stream.end();
    });
    return stream;
  };
  runtime.registerProvider('main', { api: 'openai-completions', apiKey: 'fixture-only', baseUrl: 'http://fixture.invalid', models: [scripted],
    streamSimple: answering(context => {
      declared.push(getCurrentTools(context.messages));
      requests.push(structuredClone(context.messages));
      const reply = replies.shift(); assert.notEqual(reply, undefined, 'no unexpected inference');
      return typeof reply === 'string' ? [{ type: 'text', text: reply }] : reply;
    }) });
  const manager = sdk.SessionManager.create(cwd, sessionsIn(directory, agentDir));
  const ids = history(manager);
  const { session } = await sdk.createAgentSession({ cwd, agentDir, modelRuntime: runtime, model: runtime.getModel('main', 'scripted'), thinkingLevel: 'off',
    settingsManager: settings, resourceLoader: loader, sessionManager: manager });
  const errors = []; await session.bindExtensions({ mode: 'rpc', onError: error => errors.push(error) });
  t.after(async () => {
    await session.extensionRunner.emit({ type: 'session_shutdown', reason: 'quit' });
    await session.abort(); session.dispose();
    // The session wrote its file once more as it ended, after the scratch directory's own removal had run.
    rmSync(directory, { recursive: true, force: true });
    if (previous === undefined) delete process.env.PI_CODING_AGENT_DIR; else process.env.PI_CODING_AGENT_DIR = previous;
  });
  /** The result message of the model's tool call `id`. */
  const result = id => manager.getBranch().find(entry => entry.type === 'message' && entry.message.role === 'toolResult' && entry.message.toolCallId === id).message;
  /** One turn in which the model makes these tool calls (`{id, name, arguments}`) and then ends. */
  const turn = async calls => {
    replies.push(calls.map(call => ({ type: 'toolCall', ...call })), 'Done.');
    await session.prompt('Continue.');
    return calls.map(call => result(call.id));
  };
  return { directory, agentDir, cwd, session, manager, loader, replies, declared, requests, errors, seen, result, turn, prepared, ids };
}

/** A journal of the project `cwd` under `agentDir`, written as a session of the project writes it. */
export const journalOf = (t, agentDir, cwd) => journalIn(t, journalDirectory(agentDir, cwd), resolveProject(cwd));

/** The context window of the scripted model: small enough that `archivableHistory` is archived at the first boundary. */
const ARCHIVING_CONTEXT_WINDOW = 80000;
export const ARCHIVED_NOTES = 12;
const FILLER = 'lorem ipsum dolor sit amet consectetur adipiscing elit sed do eiusmod tempor ';
/** Note `index` of the archived output: one line of plain words, so that an excerpt of it is the text itself. */
export const archivedNote = index => `KESTREL-${String(index).padStart(2, '0')} the gateway was restarted for the rollout of build ${1000 + index}`;
/**
 * A session's history whose one old tool result the context archive moves out at the first completed boundary: twelve
 * notes in plain words, far apart, and then recent turns that stay. Returns the entry ids of the call and its result.
 */
export function archivableHistory(manager) {
  manager.appendMessage({ role: 'user', content: 'Look at the rollout log.', timestamp: 1 });
  const input = manager.appendMessage(assistant([{ type: 'toolCall', id: 'old-call', name: 'bash', arguments: { command: 'cat rollout.log' } }]));
  const text = Array.from({ length: ARCHIVED_NOTES }, (_unused, index) => `${archivedNote(index)} ${FILLER.repeat(220)}`).join('');
  const output = manager.appendMessage({ role: 'toolResult', toolCallId: 'old-call', toolName: 'bash', content: [{ type: 'text', text }], isError: false, timestamp: 2 });
  for (let turn = 0; turn < 7; turn++) manager.appendMessage(assistant([{ type: 'text', text: `Recent working state ${turn}\n${'t'.repeat(12000)}` }], { timestamp: 3 + turn }));
  return { input, output };
}
/** Runs one turn without a tool call, at whose boundary the context archive archives what is due. */
export async function archive(f) {
  f.replies.push('Archived.');
  await f.session.prompt('Continue.');
}

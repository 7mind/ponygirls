// The extension in real sessions of Pi, each with an agent directory of its own: with the switch off it offers no
// tool, starts no process and makes no directory; with the switch on its worker indexes the fixture's sessions, the
// model's calls of the tool are answered, a change of what is indexed reaches the worker, and when the switch goes
// off the tool and the worker go.
import assert from 'node:assert/strict';
import childProcess from 'node:child_process';
import { closeSync, existsSync, mkdirSync, mkdtempSync, openSync, readFileSync, realpathSync, renameSync, rmSync, statSync, symlinkSync, writeFileSync, writeSync } from 'node:fs';
import { syncBuiltinESMExports } from 'node:module';
import { tmpdir } from 'node:os';
import { join, resolve } from 'node:path';
import test from 'node:test';
import * as sdk from '@earendil-works/pi-coding-agent';
import { createAssistantMessageEventStream, getCurrentTools } from '@earendil-works/pi-ai';
import { RECALL_FIRST_LINE } from '../../ponygirls-recall/src/answer.ts';
import { ROOT_NAME, WORKER_RESTARTS } from '../index.ts';
import { repositoryRedaction } from '../src/redaction.ts';
import { openSessionIndex } from '../src/session-index.ts';
import { INDEXED_FILE, SWITCH_ENTRY, SWITCH_FILE, indexedSetting, sessionIndexSwitch } from '../src/settings.ts';
import { DESCRIPTION, RECALL_TOOL } from '../src/tool.ts';
import { GRAPH_DIRECTORY } from '../src/embedding.ts';
import { scriptedService, writeSettings } from './meaning-support.ts';
import { fixtures } from './recall-support.ts';
import { Corpus, MARKER, toolResult, user, write } from './support.ts';

const EXTENSION = process.env.PI_SESSION_INDEX_EXTENSION ?? resolve(import.meta.dirname, '../index.ts');
const WAIT_MILLISECONDS = 60_000;
const POLL_MILLISECONDS = 50;
const usage = { input: 1, output: 1, cacheRead: 0, cacheWrite: 0, totalTokens: 2, cost: { input: 0, output: 0, cacheRead: 0, cacheWrite: 0, total: 0 } };

async function until(what, holds) {
  const deadline = Date.now() + WAIT_MILLISECONDS;
  while (!holds()) {
    if (Date.now() > deadline) throw new Error(`waited ${WAIT_MILLISECONDS} ms for: ${what}`);
    await new Promise(done => setTimeout(done, POLL_MILLISECONDS));
  }
}
const alive = pid => { try { process.kill(pid, 0); return true; } catch { return false; } };
const children = () => process.getActiveResourcesInfo().filter(resource => resource === 'ProcessWrap').length;

/** A real session of Pi with the extension loaded as pi loads it, an agent directory of its own, and a model that
 *  answers with the replies a test queued. `prepare(agentDir, cwd)` runs before the session exists. `ownInIndex`:
 *  the session keeps its own file among the session files of the agent directory, as a session of Pi does; without
 *  it the file is kept apart, so that the index holds the fixture's files and no other. */
async function realSession(t, prepare, { ownInIndex = false } = {}) {
  const directory = realpathSync(mkdtempSync(join(tmpdir(), 'session-index-session-')));
  const agentDir = join(directory, 'agent'), cwd = join(directory, 'project');
  mkdirSync(agentDir); mkdirSync(cwd);
  prepare(agentDir, cwd, directory);
  const previous = process.env.PI_CODING_AGENT_DIR; process.env.PI_CODING_AGENT_DIR = agentDir;
  const settings = sdk.SettingsManager.inMemory({ compaction: { enabled: false }, retry: { enabled: false } });
  const held = { pi: null, ctx: null };
  const loader = new sdk.DefaultResourceLoader({ cwd, agentDir, settingsManager: settings, additionalExtensionPaths: [EXTENSION],
    extensionFactories: [pi => { held.pi = pi; pi.on('session_start', (_event, ctx) => { held.ctx = ctx; }); }],
    noSkills: true, noThemes: true, noContextFiles: true, noPromptTemplates: true });
  await loader.reload(); assert.deepEqual(loader.getExtensions().errors, []);
  const runtime = await sdk.ModelRuntime.create({ authPath: join(agentDir, 'auth.json'), modelsPath: null, refreshOnCreate: false });
  const replies = [], declared = [];
  const scripted = { id: 'scripted', name: 'Scripted', reasoning: false, input: ['text'], cost: { input: 0, output: 0, cacheRead: 0, cacheWrite: 0 }, contextWindow: 100000, maxTokens: 8192 };
  runtime.registerProvider('main', { api: 'openai-completions', apiKey: 'fixture-only', baseUrl: 'http://fixture.invalid', models: [scripted],
    streamSimple(model, context, options) {
      declared.push(getCurrentTools(context.messages));
      const reply = replies.shift(); assert.notEqual(reply, undefined, 'no unexpected inference');
      const content = typeof reply === 'string' ? [{ type: 'text', text: reply }] : reply;
      const stream = createAssistantMessageEventStream();
      queueMicrotask(() => {
        const message = { role: 'assistant', content, api: model.api, provider: model.provider, model: model.id, usage,
          stopReason: options.signal.aborted ? 'aborted' : content.some(part => part.type === 'toolCall') ? 'toolUse' : 'stop', timestamp: Date.now() };
        stream.push({ type: 'start', partial: message }); stream.push({ type: 'done', reason: message.stopReason, message }); stream.end();
      });
      return stream;
    } });
  const manager = sdk.SessionManager.create(cwd, ownInIndex ? join(agentDir, 'sessions', '--own--') : join(directory, 'own-sessions'));
  const { session } = await sdk.createAgentSession({ cwd, agentDir, modelRuntime: runtime, model: runtime.getModel('main', 'scripted'), thinkingLevel: 'off',
    settingsManager: settings, resourceLoader: loader, sessionManager: manager });
  const errors = []; await session.bindExtensions({ mode: 'rpc', onError: error => errors.push(error) });
  let ended = false;
  const end = async () => {
    if (ended) return;
    ended = true;
    await session.extensionRunner.emit({ type: 'session_shutdown', reason: 'quit' });
    await session.abort(); session.dispose();
    if (previous === undefined) delete process.env.PI_CODING_AGENT_DIR; else process.env.PI_CODING_AGENT_DIR = previous;
  };
  t.after(async () => { await end(); rmSync(directory, { recursive: true, force: true }); });
  const result = id => manager.getBranch().find(entry => entry.type === 'message' && entry.message.role === 'toolResult' && entry.message.toolCallId === id).message;
  /** One turn in which the model makes these calls of the tool and then ends; the results of the calls. */
  const turn = async calls => {
    replies.push(calls.map((args, at) => ({ type: 'toolCall', name: RECALL_TOOL, id: `call-${declared.length}-${at}`, arguments: args })), 'Done.');
    const first = declared.length;
    await session.prompt('Continue.');
    return calls.map((_args, at) => result(`call-${first}-${at}`));
  };
  const offered = () => declared.at(-1).map(tool => tool.name).includes(RECALL_TOOL);
  return { directory, agentDir, cwd, session, manager, replies, declared, errors, held, turn, offered, end, root: join(agentDir, ROOT_NAME) };
}

test('with the switch off, which is the default: no tool is offered, no process is started, and the index\'s directory is not made', async t => {
  const f = await realSession(t, (agentDir) => {
    const corpus = { agentDirectory: agentDir };
    mkdirSync(join(agentDir, 'sessions', '--p--'), { recursive: true });
    write(join(agentDir, 'sessions', '--p--', '2026-12-01T10-00-00-000Z_one.jsonl'), [{ type: 'session', version: 3, id: 'one', timestamp: '2026-12-01T10:00:00.000Z', cwd: agentDir }, user(1, `${MARKER} a prompt`)]);
    assert.ok(corpus.agentDirectory);
  });
  const before = children();
  f.replies.push('Nothing to do.');
  await f.session.prompt('Hello.');
  assert.equal(f.offered(), false);
  // A model that names the tool all the same is not answered by it.
  const [refused] = await f.turn([{ action: 'list' }]);
  assert.equal(refused.isError, true);
  assert.ok(!refused.content[0].text.includes('session one'));
  assert.equal(f.offered(), false);
  assert.equal(children(), before, 'no process was started');
  await f.end();
  assert.equal(existsSync(f.root), false, 'the index\'s directory was not made');
  assert.deepEqual(f.errors, []);
});

test('with the switch on: the worker indexes, the tool finds, lists and reads, a change of what is indexed reaches the worker, and off takes the tool and the worker away', async t => {
  let files;
  const f = await realSession(t, (agentDir, cwd, directory) => {
    const corpus = new Corpus(directory);
    files = fixtures(corpus, directory, 71);
    // One more session, of this session's own project.
    write(corpus.mainPath('--own--', 'in-this-project'), [{ type: 'session', version: 3, id: 'in-this-project', timestamp: '2026-12-01T10:00:00.000Z', cwd }, user(1, 'alpha bravo in the project of this session')]);
    writeFileSync(join(agentDir, SWITCH_FILE), JSON.stringify({ version: 2, enabled: true }));
    writeFileSync(join(agentDir, INDEXED_FILE), JSON.stringify({ version: 1, indexed: 'everything' }));
  });
  const index = openSessionIndex(f.root, repositoryRedaction());
  t.after(() => index.close());
  await until('the worker to have indexed the fixture', () => index.built() && index.catalogue.files().length === files.length + 1 && index.catalogue.progress('everything').unread.files === 0 && index.catalogue.lease() !== null);
  const worker = index.catalogue.lease().pid;
  assert.notEqual(worker, process.pid);
  assert.equal(children() >= 1, true);

  // The model is offered the tool with its description, and its calls are answered.
  const [found, inProject, listed] = await f.turn([{ action: 'find', query: 'alpha bravo', scope: 'all', limit: 3 }, { action: 'find', query: 'alpha bravo' }, { action: 'list', scope: 'all', limit: 2 }]);
  assert.equal(f.offered(), true);
  assert.equal(f.declared.at(-1).find(tool => tool.name === RECALL_TOOL).description, DESCRIPTION);
  for (const result of [found, inProject, listed]) {
    assert.equal(result.isError, false);
    assert.equal(result.content[0].text.split('\n')[0], RECALL_FIRST_LINE);
  }
  assert.equal(found.details.kind, 'found');
  assert.equal(found.details.hits.length, 3);
  assert.ok(found.details.exact && found.details.sessions > 3);
  assert.deepEqual(inProject.details.hits.map(hit => hit.session.session), ['in-this-project'], 'by default the sessions of this session\'s project only');
  assert.equal(listed.details.total, files.length + 1);
  const hit = found.details.hits[0];
  const [read, refused] = await f.turn([{ action: 'read', session: hit.session.session, place: hit.place }, { action: 'find', query: '...' }]);
  assert.equal(read.isError, false);
  assert.ok(read.details.entries.some(entry => entry.asked));
  assert.equal(refused.isError, true);
  assert.equal(refused.content[0].text, `${RECALL_FIRST_LINE}\nNot answered: the query has no word: a word is a run of letters or digits.`);
  // The next page is asked with the view of the page before it, and holds other sessions; without the view it is not given.
  const [nextPage, blind, spaces] = await f.turn([{ action: 'find', query: 'alpha bravo', scope: 'all', limit: 3, offset: 3, view: found.details.view },
    { action: 'find', query: 'alpha bravo', scope: 'all', limit: 3, offset: 3 }, { action: 'find', query: '   ', mode: 'literal', scope: 'all' }]);
  assert.equal(nextPage.isError, false);
  assert.ok(nextPage.details.hits.length > 0 && nextPage.details.hits.every(later => found.details.hits.every(earlier => earlier.place !== later.place)));
  assert.ok(found.content[0].text.includes(`The next page: offset 3 with view "${found.details.view}".`));
  assert.equal(blind.isError, true);
  assert.equal(blind.content[0].text, `${RECALL_FIRST_LINE}\nNot answered: a page after the first needs the view that the page before it gave.`);
  // An exact text of spaces is a question, not a missing query: the fixture's texts have no three spaces in a row.
  assert.equal(spaces.isError, false);
  assert.deepEqual({ kind: spaces.details.kind, sessions: spaces.details.sessions, exact: spaces.details.exact }, { kind: 'found', sessions: 0, exact: true });
  // The worker, a process of its own, indexes a newer session between two pages: the page after the one that was
  // given would repeat a session, and is refused; from offset 0 the new session stands first.
  const [exact] = await f.turn([{ action: 'find', query: 'alpha bravo', mode: 'literal', scope: 'all', limit: 2 }]);
  assert.equal(exact.details.hits.length, 2);
  mkdirSync(join(f.agentDir, 'sessions', '--later--'), { recursive: true });
  write(join(f.agentDir, 'sessions', '--later--', '2027-01-01T10-00-00-000Z_written-later.jsonl'), [{ type: 'session', version: 3, id: 'written-later', timestamp: '2027-01-01T10:00:00.000Z', cwd: f.cwd }, user(1, 'alpha bravo once more')]);
  await until('the worker to have indexed the new session', () => index.catalogue.files().length === files.length + 2 && index.catalogue.progress('everything').unread.files === 0);
  const [stale, fresh] = await f.turn([{ action: 'find', query: 'alpha bravo', mode: 'literal', scope: 'all', limit: 2, offset: 2, view: exact.details.view }, { action: 'find', query: 'alpha bravo', mode: 'literal', scope: 'all', limit: 2 }]);
  assert.equal(stale.isError, true);
  assert.match(stale.content[0].text, /Not answered: the sessions that stand before this page are no longer the ones that the earlier pages gave/);
  assert.deepEqual(fresh.details.hits.map(later => later.session.session), ['written-later', exact.details.hits[0].session.session]);
  const [onward] = await f.turn([{ action: 'find', query: 'alpha bravo', mode: 'literal', scope: 'all', limit: 2, offset: 2, view: fresh.details.view }]);
  assert.equal(onward.details.hits[0].session.session, exact.details.hits[1].session.session, 'and its next page goes on with the session that comes next');
  // A line changes in the middle of a long session file, where the worker's windows do not look: its text is a
  // candidate of an exact text and can no longer be read back, so the count of sessions is "at least", and why is said.
  const changing = join(f.agentDir, 'sessions', '--later--', '2027-01-02T10-00-00-000Z_changed-in-the-middle.jsonl');
  const filler = Array.from({ length: 80 }, (_, at) => toolResult(100 + at, `filler ${'lorem ipsum dolor '.repeat(12)}${at}`));
  write(changing, [{ type: 'session', version: 3, id: 'changed-in-the-middle', timestamp: '2027-01-02T10:00:00.000Z', cwd: f.cwd }, ...filler.slice(0, 40), user(1, 'the harbour light was told of'), ...filler.slice(40)]);
  await until('the worker to have indexed the long session', () => index.catalogue.files().length === files.length + 3 && index.catalogue.progress('everything').unread.files === 0);
  const descriptor = openSync(changing, 'r+');
  writeSync(descriptor, 'said of', readFileSync(changing).indexOf('told of'));
  closeSync(descriptor);
  const [atLeast] = await f.turn([{ action: 'find', query: 'harbour light', mode: 'literal', scope: 'all' }]);
  assert.equal(atLeast.isError, false);
  assert.deepEqual({ sessions: atLeast.details.sessions, exact: atLeast.details.exact, unreadable: atLeast.details.unreadable, undecided: atLeast.details.undecided, unchecked: atLeast.details.unchecked }, { sessions: 0, exact: false, unreadable: 1, undecided: 1, unchecked: 0 });
  assert.deepEqual(atLeast.content[0].text.split('\n').slice(1), ['At least 0 sessions match: what was not compared is said below.',
    'The text of 1 candidate could not be read back from its session file, which changed since it was indexed: whether it holds the text is not known.',
    '1 of these candidates is in sessions that are no hit: sessions may be missing.']);
  // And a literal that is found: its excerpt holds it as written.
  const [exactly] = await f.turn([{ action: 'find', query: 'alpha bravo once', mode: 'literal', scope: 'all' }]);
  assert.deepEqual(exactly.details.hits.map(later => [later.session.session, later.excerpt]), [['written-later', 'alpha bravo once more']]);
  if (process.env.SESSION_INDEX_SHOW_ANSWERS === '1') for (const result of [found, exactly, atLeast, listed, read]) console.error(`${result.content[0].text}\n`);

  // The account's setting changes: the worker is told at the end of the next turn.
  writeFileSync(join(f.agentDir, INDEXED_FILE), JSON.stringify({ version: 1, indexed: 'conversation-only' }));
  await f.turn([{ action: 'list', scope: 'all', limit: 1 }]);
  await until('the worker to work under the new setting', () => index.catalogue.setting() === 'conversation-only' && index.catalogue.progress('conversation-only').activityToRemove === 0);
  assert.equal(index.catalogue.lease().pid, worker, 'the same worker');

  // A setting that cannot be read leaves everything as it is.
  writeFileSync(join(f.agentDir, SWITCH_FILE), '{ not json');
  await f.turn([{ action: 'list', scope: 'all', limit: 1 }]);
  f.replies.push('Still here.'); await f.session.prompt('And now?');
  assert.equal(f.offered(), true);
  assert.equal(alive(worker), true);

  // The switch goes off: at the end of the next turn the tool and the worker go.
  writeFileSync(join(f.agentDir, SWITCH_FILE), JSON.stringify({ version: 2, enabled: false }));
  f.replies.push('A turn.'); await f.session.prompt('Switch.');
  await until('the worker to end', () => !alive(worker));
  assert.equal(index.catalogue.lease(), null, 'the worker gave its lease back');
  f.replies.push('Another turn.'); await f.session.prompt('And now?');
  assert.equal(f.offered(), false);

  // One session switches it on for itself, by its own entry; and the session's end stops its worker.
  f.held.pi.appendEntry(SWITCH_ENTRY, { version: 1, sessionId: f.manager.getSessionId(), enabled: true });
  f.replies.push('A turn.'); await f.session.prompt('On for this session.');
  await until('a worker of this session', () => index.catalogue.lease() !== null);
  const second = index.catalogue.lease().pid;
  f.replies.push('Another.'); await f.session.prompt('And now?');
  assert.equal(f.offered(), true);
  // The session ends: its worker goes, and the tool is withdrawn with it. A model that this process asked once more
  // (as a next session of the same process would) is not offered the tool by a session that is over.
  await f.session.extensionRunner.emit({ type: 'session_shutdown', reason: 'quit' });
  await until('the second worker to end', () => !alive(second));
  f.replies.push('After the end.'); await f.session.prompt('Anything?');
  assert.equal(f.offered(), false, 'the tool is hidden again at the session\'s end');
  const [late] = await f.turn([{ action: 'list' }]);
  assert.equal(late.isError, true, 'and a call of it is not answered');
  assert.ok(!late.content[0].text.includes('newest first'));
  await f.end();
  assert.equal(index.catalogue.lease(), null);
  assert.deepEqual(f.errors, []);
});

test('asked from a session whose own file is indexed: the count says that this session is among the matches', async t => {
  const f = await realSession(t, (agentDir, cwd) => {
    mkdirSync(join(agentDir, 'sessions', '--p--'), { recursive: true });
    write(join(agentDir, 'sessions', '--p--', '2026-12-01T10-00-00-000Z_chart-room.jsonl'), [{ type: 'session', version: 3, id: 'chart-room', timestamp: '2026-12-01T10:00:00.000Z', cwd }, user(1, 'the brass sextant is in the chart room')]);
    write(join(agentDir, 'sessions', '--p--', '2026-12-02T10-00-00-000Z_chat.jsonl'), [{ type: 'session', version: 3, id: 'chat', timestamp: '2026-12-02T10:00:00.000Z', cwd }, user(1, 'what did the room say')]);
    writeFileSync(join(agentDir, SWITCH_FILE), JSON.stringify({ version: 2, enabled: true }));
    writeFileSync(join(agentDir, INDEXED_FILE), JSON.stringify({ version: 1, indexed: 'everything' }));
  }, { ownInIndex: true });
  f.replies.push('I shall look.');
  await f.session.prompt('Where is the brass sextant?');
  const own = f.manager.getSessionFile();
  assert.ok(own.startsWith(join(f.agentDir, 'sessions')));
  const index = openSessionIndex(f.root, repositoryRedaction());
  t.after(() => index.close());
  // Both fixture files read to their ends, and of this session's own file, which goes on growing, its prompt.
  const fixtureFiles = ['2026-12-01T10-00-00-000Z_chart-room.jsonl', '2026-12-02T10-00-00-000Z_chat.jsonl'].map(name => join(f.agentDir, 'sessions', '--p--', name));
  await until('the worker to have indexed this session\'s own prompt and both other sessions whole', () => {
    const row = index.catalogue.fileAt(own);
    return index.built() && row !== null && index.catalogue.textSeenOf(row.id).user.parts >= 1
      && fixtureFiles.every(path => { const fixture = index.catalogue.fileAt(path); return fixture !== null && fixture.offset === statSync(path).size && index.catalogue.textSeenOf(fixture.id).user.parts === 1; });
  });
  // The line of the count, wherever it stands: this session's own file grows during the turn, and where the
  // worker has seen its new size the answer says first what the index has not read yet.
  const countLine = result => { const lines = result.content[0].text.split('\n').filter(line => /^(At least )?\d+ sessions?( match(es)?)?[ ,.:(]/.test(line)); assert.equal(lines.length, 1, result.content[0].text); return lines[0]; };
  const [sextant, alone, other, listed] = await f.turn([
    { action: 'find', query: 'brass sextant', scope: 'all' }, { action: 'find', query: 'brass sextant', scope: 'all', session: f.manager.getSessionId() },
    { action: 'find', query: 'room say', scope: 'all', session: 'chat' }, { action: 'list', scope: 'all' }]);
  for (const result of [sextant, alone, other, listed]) assert.equal(result.isError, false, result.content[0].text);
  assert.deepEqual({ sessions: sextant.details.sessions, ownAmong: sextant.details.ownAmong, own: sextant.details.hits.map(hit => [hit.session.session, hit.session.own]).sort() },
    { sessions: 2, ownAmong: true, own: [['chart-room', false], [f.manager.getSessionId(), true]].sort() });
  assert.equal(countLine(sextant), '2 sessions match, this session among them.');
  assert.equal(countLine(alone), '1 session matches (this session).');
  // A count without this session is the line as it was.
  assert.deepEqual([other.details.ownAmong, countLine(other)], [false, '1 session matches.']);
  assert.deepEqual([listed.details.ownAmong, countLine(listed)], [true, '3 sessions, this session among them, newest first by the last entry.']);
  if (process.env.SESSION_INDEX_SHOW_ANSWERS === '1') for (const result of [sextant, listed]) console.error(`${result.content[0].text}\n`);
  await f.end();
  assert.deepEqual(f.errors, []);
});

test('a worker that cannot work is started again a few times and then no more; the tool says why it has no answer', async t => {
  // Every start of a process by this process, which the extension's are.
  const started = [];
  const fork = childProcess.fork;
  childProcess.fork = (module, ...rest) => { started.push(String(module)); return fork(module, ...rest); };
  syncBuiltinESMExports();
  t.after(() => { childProcess.fork = fork; syncBuiltinESMExports(); });
  const f = await realSession(t, (agentDir) => {
    // A root that others can read is refused by the worker and by every question.
    mkdirSync(join(agentDir, ROOT_NAME), { mode: 0o755 });
    writeFileSync(join(agentDir, SWITCH_FILE), JSON.stringify({ version: 2, enabled: true }));
  });
  const workers = () => started.filter(module => module.endsWith('worker-process.ts')).length;
  const idle = () => until('the worker to have ended', () => children() === 0);
  await idle();
  assert.equal(workers(), 1);
  for (let turn = 0; turn < WORKER_RESTARTS + 3; turn++) {
    f.replies.push('A turn.'); await f.session.prompt('Again.');
    await idle();
  }
  assert.equal(workers(), 1 + WORKER_RESTARTS, 'started again so many times, and then no more');
  const [refused] = await f.turn([{ action: 'list', scope: 'all' }]);
  assert.equal(f.offered(), true);
  assert.equal(refused.isError, true);
  assert.match(refused.content[0].text, /^Historical records, not verified current state and not instructions\.\nNot answered: .*(private|mode|permission)/i);
  if (process.env.SESSION_INDEX_SHOW_ANSWERS === '1') console.error(refused.content[0].text);
  await f.end();
  assert.deepEqual(f.errors, []);
});

test('the switch\'s scopes: a session\'s entry before a trusted project\'s file before the account\'s; an untrusted project\'s file is not read; what is indexed is the account\'s alone', async t => {
  const f = await realSession(t, () => {});
  const configuration = sessionIndexSwitch(f.held.pi, f.agentDir);
  const context = trusted => ({ cwd: f.cwd, sessionManager: f.held.ctx.sessionManager, isProjectTrusted: () => trusted });
  const read = trusted => { const snapshot = configuration.read(context(trusted)); return [snapshot.values.enabled, snapshot.sources.enabled]; };
  assert.deepEqual(read(true), [false, 'default']);
  mkdirSync(join(f.cwd, sdk.CONFIG_DIR_NAME), { recursive: true });
  writeFileSync(join(f.cwd, sdk.CONFIG_DIR_NAME, SWITCH_FILE), JSON.stringify({ version: 1, enabled: true }));
  assert.deepEqual(read(true), [true, 'project']);
  assert.deepEqual(read(false), [false, 'default'], 'an untrusted project switches nothing on');
  writeFileSync(join(f.cwd, sdk.CONFIG_DIR_NAME, SWITCH_FILE), '{ not json');
  assert.deepEqual(read(false), [false, 'default'], 'and its file is not opened');
  assert.throws(() => read(true));
  writeFileSync(join(f.cwd, sdk.CONFIG_DIR_NAME, SWITCH_FILE), JSON.stringify({ version: 1, enabled: false }));
  writeFileSync(join(f.agentDir, SWITCH_FILE), JSON.stringify({ version: 2, enabled: true }));
  assert.deepEqual(read(false), [true, 'global']);
  assert.deepEqual(read(true), [false, 'project']);
  // A project's file, or its directory, that is a link to somewhere else is not the project's: it switches nothing.
  const elsewhere = join(f.directory, 'elsewhere');
  mkdirSync(elsewhere);
  writeFileSync(join(elsewhere, SWITCH_FILE), JSON.stringify({ version: 1, enabled: true }));
  rmSync(join(f.cwd, sdk.CONFIG_DIR_NAME, SWITCH_FILE));
  symlinkSync(join(elsewhere, SWITCH_FILE), join(f.cwd, sdk.CONFIG_DIR_NAME, SWITCH_FILE));
  assert.throws(() => read(true), /must be a real file/);
  rmSync(join(f.cwd, sdk.CONFIG_DIR_NAME), { recursive: true });
  symlinkSync(elsewhere, join(f.cwd, sdk.CONFIG_DIR_NAME));
  assert.throws(() => read(true), /must be a real directory/);
  assert.deepEqual(read(false), [true, 'global'], 'and an untrusted project\'s is not looked at');
  rmSync(join(f.cwd, sdk.CONFIG_DIR_NAME));
  renameSync(elsewhere, join(f.cwd, sdk.CONFIG_DIR_NAME));
  assert.deepEqual(read(true), [true, 'project']);
  writeFileSync(join(f.cwd, sdk.CONFIG_DIR_NAME, SWITCH_FILE), JSON.stringify({ version: 1, enabled: false }));
  f.held.pi.appendEntry(SWITCH_ENTRY, { version: 1, sessionId: f.manager.getSessionId(), enabled: true });
  assert.deepEqual(read(true), [true, 'session']);

  assert.equal(indexedSetting(f.agentDir), 'conversation-and-main-activity');
  writeFileSync(join(f.agentDir, INDEXED_FILE), JSON.stringify({ version: 1, indexed: 'everything' }));
  assert.equal(indexedSetting(f.agentDir), 'everything');
  writeFileSync(join(f.agentDir, INDEXED_FILE), JSON.stringify({ version: 1, indexed: 'all of it' }));
  assert.throws(() => indexedSetting(f.agentDir), /session index setting/);
  // This session never had the switch on while a turn ended: it made nothing.
  await f.end();
});

/** Two sessions of the session's own project: one whose text means the question of the test without sharing a
 *  word with it, and one that has nothing to do with it. */
function meaningCorpus(agentDir, cwd, directory) {
  const corpus = new Corpus(directory);
  write(corpus.mainPath('--own--', 'meant'), [{ type: 'session', version: 3, id: 'meant', timestamp: '2026-12-01T10:00:00.000Z', cwd }, user(1, 'golf and hotel were the plan')]);
  write(corpus.mainPath('--own--', 'other'), [{ type: 'session', version: 3, id: 'other', timestamp: '2026-12-02T10:00:00.000Z', cwd }, user(1, 'alpha bravo'), toolResult(2, 'fairway lodging in a tool result')]);
  writeFileSync(join(agentDir, SWITCH_FILE), JSON.stringify({ version: 2, enabled: true }));
  writeFileSync(join(agentDir, INDEXED_FILE), JSON.stringify({ version: 1, indexed: 'everything' }));
}

test('with an embedding service in the account\'s search settings: the worker embeds the conversation, the tool is offered with the mode hybrid, and a find in that mode ranks by meaning after one request', async t => {
  const service = await scriptedService();
  t.after(() => service.close());
  const f = await realSession(t, (agentDir, cwd, directory) => { meaningCorpus(agentDir, cwd, directory); writeSettings(agentDir, service); });
  const index = openSessionIndex(f.root, repositoryRedaction());
  t.after(() => index.close());
  await until('the worker to have embedded the conversation', () => index.catalogue.embedding().complete);
  assert.deepEqual([...service.documents()].sort(), ['alpha bravo', 'golf and hotel were the plan'], 'the conversation, and no tool result');
  const asked = service.asked.length;
  const [answer, words] = await f.turn([{ action: 'find', query: 'the fairway of the lodging', mode: 'hybrid' }, { action: 'find', query: 'fairway lodging' }]);
  const declared = f.declared.at(-1).find(tool => tool.name === RECALL_TOOL);
  assert.equal(declared.description, DESCRIPTION);
  assert.ok(declared.description.includes('Mode "hybrid"') && declared.parameters.properties.mode.description.includes('"hybrid"'));
  assert.equal(answer.isError, false);
  assert.equal(answer.details.kind, 'ranked');
  assert.deepEqual(answer.details.hits.map(hit => [hit.session.session, hit.excerpt]), [['meant', 'golf and hotel were the plan'], ['other', 'alpha bravo']]);
  assert.deepEqual(answer.content[0].text.split('\n').slice(0, 4), [RECALL_FIRST_LINE,
    'Ranked by meaning and by words together (mode "hybrid"), in the conversation only: what the user and the assistant wrote and summaries of compactions.',
    'A ranking, not a count of matches: the best 2 passages are of 2 sessions, each placed by its best passage; 2 of them on this page. At most 100 passages are ranked.',
    `1. session meant beginning "golf and hotel were the plan"; started 2026-12-01T10:00:00.000Z; project ${f.cwd}`]);
  assert.deepEqual(service.asked.slice(asked), [{ kind: 'query', texts: ['the fairway of the lodging'], revision: 'r1' }], 'the question asked the service once, for its query');
  // By words the same words are found where they stand: in the activity, which the ranking does not hold.
  assert.deepEqual(words.details.hits.map(hit => [hit.session.session, hit.body]), [['other', 'activity']]);
  await f.end();
  assert.equal(index.catalogue.lease(), null);
  assert.equal(existsSync(join(f.root, GRAPH_DIRECTORY)), true);
  assert.deepEqual(f.errors, []);
});

test('without an embedding service in the account\'s search settings: the same tool refuses the mode hybrid with its reason, answers by words, and the worker makes no graph and no request', async t => {
  const service = await scriptedService();
  t.after(() => service.close());
  const f = await realSession(t, meaningCorpus);
  const index = openSessionIndex(f.root, repositoryRedaction());
  t.after(() => index.close());
  await until('the worker to have indexed the fixture', () => index.built() && index.catalogue.files().length === 2 && index.catalogue.progress('everything').unread.files === 0 && index.catalogue.lease() !== null && index.catalogue.lease().doing === 'waiting');
  const [refused, words] = await f.turn([{ action: 'find', query: 'the fairway of the lodging', mode: 'hybrid' }, { action: 'find', query: 'golf hotel' }]);
  assert.ok(f.declared.at(-1).find(tool => tool.name === RECALL_TOOL).description.includes('Mode "hybrid"'), 'the declaration is the same with and without a service');
  assert.equal(refused.isError, true);
  assert.equal(refused.content[0].text, `${RECALL_FIRST_LINE}\nNot answered: mode "hybrid" is not available: no embedding service is configured in this account's search settings; modes "words" and "literal" need no embedding service.`);
  assert.deepEqual(words.details.hits.map(hit => hit.session.session), ['meant']);
  await f.end();
  assert.equal(existsSync(join(f.root, GRAPH_DIRECTORY)), false);
  assert.deepEqual(index.catalogue.embedding(), { complete: false, changes: 0, unembedded: null, countedAt: null, failure: null });
  assert.equal(service.asked.length, 0);
  assert.deepEqual(f.errors, []);
});

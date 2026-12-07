// The panes in real sessions of Pi: a change saved in the settings pane is carried out at once, without a turn
// (the tool is offered or withdrawn, the worker started, told or stopped); the status pane names this session's
// worker; what a model reads of the tool is the same bytes; and Pi's own program says both commands' rows in a
// print run.
import assert from 'node:assert/strict';
import { execFile } from 'node:child_process';
import { createHash } from 'node:crypto';
import { existsSync, mkdirSync, mkdtempSync, readFileSync, readdirSync, realpathSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { dirname, join, resolve } from 'node:path';
import test from 'node:test';
import { fileURLToPath } from 'node:url';
import * as sdk from '@earendil-works/pi-coding-agent';
import { createAssistantMessageEventStream, getCurrentTools } from '@earendil-works/pi-ai';
import { PLAIN_THEME, collectPonyEntries } from '@ponygirls/pi-ui';
import { ROOT_NAME } from '../index.ts';
import { readCatalogue } from '../src/catalogue.ts';
import { INDEXED_FILE, SWITCH_ENTRY, SWITCH_FILE } from '../src/settings.ts';
import { QUESTION_THREAD, ask } from '../src/asking.ts';
import { DEFAULT_SETTING } from '../src/setting.ts';
import { RECALL_TOOL, recallTool } from '../src/tool.ts';
import { GRAPH_DIRECTORY } from '../src/embedding.ts';
import { scriptedService, writeSettings } from './meaning-support.ts';
import { DOWN, ENTER, ESCAPE, KEYS, SAVE, SPACE, TAB, WIDE, factsOf, ended, harness } from './pane-support.mjs';
import { Corpus, MARKER, header, user, write } from './support.ts';

const EXTENSION = process.env.PI_SESSION_INDEX_EXTENSION ?? resolve(import.meta.dirname, '../index.ts');
const WAIT_MILLISECONDS = 60_000;
const POLL_MILLISECONDS = 50;
const usage = { input: 1, output: 1, cacheRead: 0, cacheWrite: 0, totalTokens: 2, cost: { input: 0, output: 0, cacheRead: 0, cacheWrite: 0, total: 0 } };
/** What a model reads of the tool besides its answers: the name, the description and the parameters, as they are
 *  since the mode `hybrid` (SHA-256 of their JSON; 12288938b647… before it, at 408733cc1). The panes change none of it. */
const TOOL_AS_DECLARED = '359298fffb6cd2a55022dacd0b6e581713e0a15b711007eaadfa008fcc613dd3';

async function until(what, holds) {
  const deadline = Date.now() + WAIT_MILLISECONDS;
  while (!holds()) {
    if (Date.now() > deadline) throw new Error(`waited ${WAIT_MILLISECONDS} ms for: ${what}`);
    await new Promise(done => setTimeout(done, POLL_MILLISECONDS));
  }
}
const alive = pid => { try { process.kill(pid, 0); return true; } catch { return false; } };

/** A real session of Pi in the terminal interface, with the extension loaded as pi loads it, an agent directory
 *  of its own, a model that answers with the replies a test queued, and panes that a test reads and gives keys. */
async function realSession(t, prepare) {
  const directory = realpathSync(mkdtempSync(join(tmpdir(), 'session-index-panes-')));
  const agentDir = join(directory, 'agent'), cwd = join(directory, 'project');
  mkdirSync(agentDir); mkdirSync(cwd);
  prepare(agentDir, cwd, directory);
  const previous = process.env.PI_CODING_AGENT_DIR; process.env.PI_CODING_AGENT_DIR = agentDir;
  const settings = sdk.SettingsManager.inMemory({ compaction: { enabled: false }, retry: { enabled: false } });
  const held = { pi: null, ctx: null };
  const loader = new sdk.DefaultResourceLoader({ cwd, agentDir, settingsManager: settings, additionalExtensionPaths: [EXTENSION],
    extensionFactories: [pi => { held.pi = pi; pi.on('session_start', (_event, ctx) => { held.ctx = ctx; }); }], noSkills: true, noThemes: true, noContextFiles: true, noPromptTemplates: true });
  await loader.reload(); assert.deepEqual(loader.getExtensions().errors, []);
  const runtime = await sdk.ModelRuntime.create({ authPath: join(agentDir, 'auth.json'), modelsPath: null, refreshOnCreate: false });
  const replies = [], declared = [];
  const scripted = { id: 'scripted', name: 'Scripted', reasoning: false, input: ['text'], cost: { input: 0, output: 0, cacheRead: 0, cacheWrite: 0 }, contextWindow: 100000, maxTokens: 8192 };
  runtime.registerProvider('main', { api: 'openai-completions', apiKey: 'fixture-only', baseUrl: 'http://fixture.invalid', models: [scripted],
    streamSimple(model, context, options) {
      declared.push(getCurrentTools(context.messages));
      const reply = replies.shift(); assert.notEqual(reply, undefined, 'no unexpected inference');
      const stream = createAssistantMessageEventStream();
      queueMicrotask(() => {
        const message = { role: 'assistant', content: [{ type: 'text', text: reply }], api: model.api, provider: model.provider, model: model.id, usage,
          stopReason: options.signal.aborted ? 'aborted' : 'stop', timestamp: Date.now() };
        stream.push({ type: 'start', partial: message }); stream.push({ type: 'done', reason: message.stopReason, message }); stream.end();
      });
      return stream;
    } });
  const manager = sdk.SessionManager.create(cwd, join(directory, 'own-sessions'));
  const { session } = await sdk.createAgentSession({ cwd, agentDir, modelRuntime: runtime, model: runtime.getModel('main', 'scripted'), thinkingLevel: 'off',
    settingsManager: settings, resourceLoader: loader, sessionManager: manager });
  const errors = [], notices = [], panes = [], selections = [];
  const choice = { at: null };
  let opened = () => {};
  await session.bindExtensions({ mode: 'tui', onError: error => errors.push(error), uiContext: {
    ...session.extensionRunner.getUIContext(),
    notify: (message, level) => { notices.push({ message, level }); },
    select: async (title, options) => { selections.push({ title, options }); return choice.at === null ? undefined : options[choice.at]; },
    custom: factory => new Promise((done, reject) => {
      const record = { closed: false, component: null, mounted: null };
      panes.push(record);
      const close = () => { if (record.closed) return; record.closed = true; done(); if (record.component !== null && record.component.dispose !== undefined) record.component.dispose(); };
      record.mounted = Promise.resolve().then(() => factory({ terminal: { rows: 60 }, requestRender() {} }, PLAIN_THEME, KEYS, close))
        .then(component => { if (!record.closed) record.component = component; }, error => { if (!record.closed) reject(error); });
      opened(record);
    }),
  } });
  let over = false;
  const end = async () => {
    if (over) return;
    over = true;
    await session.extensionRunner.emit({ type: 'session_shutdown', reason: 'quit' });
    await session.abort(); session.dispose();
    if (previous === undefined) delete process.env.PI_CODING_AGENT_DIR; else process.env.PI_CODING_AGENT_DIR = previous;
  };
  t.after(async () => { await end(); rmSync(directory, { recursive: true, force: true }); });
  /** Gives a command and answers the pane it opened, once the pane has its component. */
  const open = async (command) => {
    const next = new Promise(resolve => { opened = resolve; });
    const showing = session.prompt(command);
    const record = await next;
    await record.mounted;
    assert.notEqual(record.component, null, `${command} opens a pane: ${JSON.stringify(notices)}`);
    return { showing, pane: record.component };
  };
  const pane = () => { const record = panes.at(-1); assert.equal(record.closed, false, 'the pane is open'); return record.component; };
  /** A key that closes the settings pane for an action; answers when the pane is open again. */
  const act = async (key) => {
    const next = new Promise(resolve => { opened = resolve; });
    pane().handleInput(key);
    await (await next).mounted;
  };
  const exposure = () => held.pi.getAllTools().find(tool => tool.name === RECALL_TOOL).exposure;
  const lease = () => { const catalogue = readCatalogue(join(agentDir, ROOT_NAME)); if (catalogue === null) return null; try { return catalogue.lease(); } finally { catalogue.close(); } };
  const indexed = () => { const catalogue = readCatalogue(join(agentDir, ROOT_NAME)); if (catalogue === null) return null; try { return catalogue.setting(); } finally { catalogue.close(); } };
  return { directory, agentDir, cwd, session, manager, replies, declared, errors, notices, panes, selections, choice, held, context: () => held.ctx, open, pane, act, exposure, lease, indexed, end, root: join(agentDir, ROOT_NAME) };
}
const rows = pane => pane.render(WIDE).map(line => line.trimEnd());

test('a change saved in the settings pane is carried out at once, without a turn: the tool, the worker, what the worker indexes; and the status pane names this session\'s worker', async t => {
  const f = await realSession(t, (agentDir, _cwd, directory) => {
    const corpus = new Corpus(directory);
    for (const session of ['one', 'two']) write(corpus.mainPath('--p--', session), [header(session, directory), user(1, `${MARKER} a prompt of ${session}`)]);
    assert.equal(corpus.agentDirectory, agentDir);
  });
  assert.equal(f.exposure(), 'hidden');
  assert.equal(existsSync(f.root), false);
  // The status pane of a session that has it off.
  const off = await f.open('/session-index');
  assert.deepEqual(factsOf(rows(off.pane)), { State: 'off (default setting) · no tool, no worker, and the index is not read',
    Switch: '/session-index settings switches it on for this session, this project or the account' });
  off.pane.handleInput(ESCAPE);
  await ended(off.showing, 'the command of the status pane ends');
  assert.equal(existsSync(f.root), false, 'the panes of a session that has it off make nothing');

  // On, for this session: saved, and at once the tool is offered and a worker of this session runs.
  const settings = await f.open('/session-index settings');
  f.pane().handleInput(SPACE);
  assert.equal(f.exposure(), 'hidden', 'staged, not saved');
  await f.act(SAVE);
  assert.equal(f.exposure(), 'direct');
  assert.deepEqual(f.manager.getEntries().filter(entry => entry.type === 'custom' && entry.customType === SWITCH_ENTRY).map(entry => entry.data.enabled), [true]);
  await until('the worker of this session to hold the lease', () => { const lease = f.lease(); return lease !== null && lease.pid !== process.pid && alive(lease.pid); });
  const worker = f.lease().pid;
  await until('the worker to have read the two session files', () => { const catalogue = readCatalogue(f.root); try { return catalogue.files().length === 2 && catalogue.progress('conversation-and-main-activity').unread.files === 0; } finally { catalogue.close(); } });
  assert.equal(f.indexed(), 'conversation-and-main-activity');

  // What the account indexes: saved on the global tab, and the worker is told at once.
  f.pane().handleInput(TAB); f.pane().handleInput(TAB); f.pane().handleInput(DOWN);
  f.choice.at = 1;
  await f.act(ENTER);
  assert.equal(f.selections.at(-1).options.length, 3);
  await f.act(SAVE);
  assert.equal(readFileSync(join(f.agentDir, INDEXED_FILE), 'utf8'), '{"version":1,"indexed":"everything"}\n');
  await until('the same worker to work under the saved value', () => f.indexed() === 'everything');
  assert.equal(f.lease().pid, worker, 'the worker was told, not started anew');
  f.pane().handleInput(ESCAPE);
  await ended(settings.showing, 'the command of the settings pane ends');

  // What the panes are given of this session's half: the switch as it was last read, the saved value, and the
  // worker by its process id, which is the one that holds the lease. Read from the overview's entry, which reads
  // no file and waits for no process. The status pane says the same of the switch and of the setting; what it
  // says of the index depends on a reading under a bound, which this test does not wait on.
  const [entry] = collectPonyEntries(f.held.pi.events);
  assert.deepEqual(entry.summary(f.context()).facts[0].map(fact => [fact.label, fact.value.map(segment => segment.text).join(' · ')]), [
    ['State', 'on (session setting) · session_recall is offered'],
    ['Indexes', 'the conversation of every session · the activity of every session'],
    ['Worker', `this session's worker runs (pid ${worker})`]]);
  const status = await f.open('/session-index');
  const facts = factsOf(rows(status.pane));
  assert.equal(facts.State, 'on (session setting) · session_recall is offered');
  assert.equal(facts.Indexes, 'the conversation of every session · the activity of every session');
  status.pane.handleInput(ESCAPE);
  await ended(status.showing, 'the command of the status pane ends');

  // Off again, for this session: at once the tool is withdrawn and the worker stopped, which gives the lease back.
  const again = await f.open('/session-index settings');
  f.pane().handleInput(SPACE);
  await f.act(SAVE);
  assert.equal(f.exposure(), 'hidden');
  await until('the worker to have ended', () => !alive(worker));
  assert.equal(f.lease(), null);
  f.pane().handleInput(ESCAPE);
  await ended(again.showing, 'the command of the settings pane ends');
  assert.equal(f.declared.length, 0, 'the model was not asked once: no turn was needed');
  assert.deepEqual(f.notices, []);
  assert.deepEqual(f.errors, []);
});

test('while the file of the setting is faulty, a session that has the switch on is switched off at once by a save, and is not switched on by one', async t => {
  const f = await realSession(t, (agentDir, _cwd, directory) => {
    const corpus = new Corpus(directory);
    write(corpus.mainPath('--p--', 'one'), [header('one', directory), user(1, `${MARKER} a prompt`)]);
    writeFileSync(join(agentDir, SWITCH_FILE), JSON.stringify({ version: 2, enabled: true }));
  });
  assert.equal(f.exposure(), 'direct');
  await until('the worker of this session to hold the lease', () => { const lease = f.lease(); return lease !== null && alive(lease.pid); });
  const worker = f.lease().pid;
  // The file becomes faulty while the session has its tool and its worker.
  writeFileSync(join(f.agentDir, INDEXED_FILE), '{ not JSON');
  const settings = await f.open('/session-index settings');
  assert.ok(rows(f.pane()).join(' ').includes('switching off is carried out at once.'));
  // Off, for this session, saved with the file still faulty: carried out at once.
  f.pane().handleInput(SPACE);
  await f.act(SAVE);
  assert.equal(readFileSync(join(f.agentDir, INDEXED_FILE), 'utf8'), '{ not JSON');
  assert.equal(f.exposure(), 'hidden');
  await until('the worker to have ended', () => !alive(worker));
  assert.equal(f.lease(), null);
  // On again, with the file still faulty: the session keeps what it has, which is neither.
  f.pane().handleInput(SPACE);
  await f.act(SAVE);
  assert.deepEqual(f.manager.getEntries().filter(entry => entry.type === 'custom' && entry.customType === SWITCH_ENTRY).map(entry => entry.data.enabled), [false, true]);
  assert.equal(f.exposure(), 'hidden');
  assert.equal(f.lease(), null);
  // A value saved for the setting repairs the file, and the session follows.
  f.pane().handleInput(TAB); f.pane().handleInput(TAB); f.pane().handleInput(DOWN);
  f.choice.at = 0;
  await f.act(ENTER);
  await f.act(SAVE);
  assert.equal(readFileSync(join(f.agentDir, INDEXED_FILE), 'utf8'), '{"version":1,"indexed":"conversation-and-main-activity"}\n');
  assert.equal(f.exposure(), 'direct');
  await until('a worker of this session to hold the lease again', () => { const lease = f.lease(); return lease !== null && alive(lease.pid) && lease.pid !== worker; });
  f.pane().handleInput(ESCAPE);
  await ended(settings.showing, 'the command of the settings pane ends');
  assert.equal(f.declared.length, 0);
  assert.deepEqual(f.errors, []);
});

test('a real session whose worker embeds through a scripted service: the fact while a request is held, and when the embedding is complete', async t => {
  const service = await scriptedService();
  t.after(() => service.close());
  // The service answers what it is asked about itself, and holds every request for vectors until the test lets go.
  let release = () => {};
  const held = new Promise(resolve => { release = resolve; });
  service.coming = asked => asked.kind === 'documents' ? held : undefined;
  const texts = ['the harbour light at the quay', 'a ledger of the tide tables', 'where the gantry signal stands'];
  const f = await realSession(t, (agentDir, _cwd, directory) => {
    const corpus = new Corpus(directory);
    texts.forEach((text, at) => write(corpus.mainPath('--p--', `session-${at}`), [header(`session-${at}`, directory), user(1, text)]));
    writeFileSync(join(agentDir, SWITCH_FILE), JSON.stringify({ version: 2, enabled: true }));
    writeSettings(agentDir, service);
  });
  const record = () => { const catalogue = readCatalogue(f.root); if (catalogue === null) return null; try { return catalogue.embedding(); } finally { catalogue.close(); } };
  // The pane's own reading over this session's index, in this process and by this host's clock: the session's
  // own pane reads the same in a process under a bound, which this test does not wait on.
  const h = harness({ agentDir: f.agentDir, cwd: f.cwd, root: f.root, clock: { now: () => Date.now() } });
  const meaning = async () => factsOf((await h.status([WIDE])).drawn[0]).Meaning;
  await until('the worker to have adopted the model and counted, with its request for vectors held', () => { const now = record(); return now !== null && now.countedAt !== null && service.asked.some(asked => asked.kind === 'documents'); });
  assert.deepEqual([record().complete, record().unembedded], [false, texts.length]);
  assert.match(await meaning(), /^3 of 3 passages not embedded (\d+s|\d+m( \d+s)?) ago · mode hybrid has nothing to rank with yet · model scripted\/model, 256 wide$/);
  release();
  service.coming = () => {};
  await until('the worker to have embedded the conversation and saved its graph', () => { const now = record(); return now !== null && now.complete && existsSync(join(f.root, GRAPH_DIRECTORY)) && readdirSync(join(f.root, GRAPH_DIRECTORY)).length === 1; });
  assert.match(await meaning(), /^3 passages embedded · model scripted\/model, 256 wide · graph of 3 vectors saved (\d+s|\d+m( \d+s)?) ago$/);
  assert.deepEqual(service.queries(), [], 'no pane asked the service a question');
  assert.deepEqual(f.errors, []);
});

test('what a model reads of the tool is what it read before the panes: its name, description and parameters, declared after the pane switched it on', async t => {
  const f = await realSession(t, () => {});
  const settings = await f.open('/session-index settings');
  f.pane().handleInput(SPACE);
  await f.act(SAVE);
  f.pane().handleInput(ESCAPE);
  await ended(settings.showing, 'the command of the settings pane ends');
  f.replies.push('Nothing to do.');
  await f.session.prompt('Hello.');
  const tool = f.declared.at(-1).find(candidate => candidate.name === RECALL_TOOL);
  assert.notEqual(tool, undefined, 'the tool is offered in the turn after the save');
  const own = recallTool({ root: () => null, setting: () => DEFAULT_SETTING, ask, thread: QUESTION_THREAD });
  assert.deepEqual(JSON.parse(JSON.stringify({ name: tool.name, description: tool.description, parameters: tool.parameters })),
    JSON.parse(JSON.stringify({ name: own.name, description: own.description, parameters: own.parameters })), 'the model is declared the tool as the tool is');
  assert.equal(createHash('sha256').update(JSON.stringify({ name: own.name, description: own.description, parameters: own.parameters })).digest('hex'), TOOL_AS_DECLARED);
  assert.deepEqual(f.errors, []);
});

/** Pi's own program, as the package of the SDK names it. */
function piProgram() {
  const root = dirname(dirname(fileURLToPath(import.meta.resolve('@earendil-works/pi-coding-agent'))));
  return join(root, JSON.parse(readFileSync(join(root, 'package.json'), 'utf8')).bin.pi);
}
/** How long a print run of pi may take before it is killed and the test fails. */
const PRINT_RUN_MILLISECONDS = 40_000;

test('real Pi, print runs: both commands say their rows on the standard error; off, the run makes nothing of the index', { timeout: 120_000 }, async t => {
  const directory = realpathSync(mkdtempSync(join(tmpdir(), 'session-index-print-')));
  t.after(() => rmSync(directory, { recursive: true, force: true }));
  const agentDir = join(directory, 'home', '.pi', 'agent'), cwd = join(directory, 'project');
  mkdirSync(agentDir, { recursive: true }); mkdirSync(cwd);
  // The program itself, with no model and no network: the command is the whole run. Nothing of this process's
  // environment but the path. Its input ends at once: a print run reads what is piped to it.
  const print = async (command) => {
    const run = await new Promise(done => execFile(process.execPath, [piProgram(), '--offline', '--no-session', '--no-extensions', '--no-mcp', '--no-skills', '--no-context-files', '--no-prompt-templates',
      '-e', EXTENSION, '-p', command],
    { cwd, timeout: PRINT_RUN_MILLISECONDS, killSignal: 'SIGKILL', env: { HOME: join(directory, 'home'), PATH: process.env.PATH, PI_CODING_AGENT_DIR: agentDir, PI_OFFLINE: '1', PI_TELEMETRY: '0', XDG_RUNTIME_DIR: directory } },
    (error, stdout, stderr) => done({ error, stdout, stderr })).stdin.end());
    assert.equal(run.error, null, `${run.error}\n${run.stderr}`);
    // Pi keeps the standard output of a print run for the model's answer, and there is none: the command is not a prompt.
    assert.equal(run.stdout, '');
    return run.stderr.split('\n');
  };
  const from = (written, first) => { const at = written.indexOf(first); assert.notEqual(at, -1, written.join('\n')); return written.slice(at); };
  assert.deepEqual(from(await print('/session-index'), 'Session index: off · default').slice(0, 3), ['Session index: off · default',
    'State: off (default setting) · no tool, no worker, and the index is not read', 'Switch: /session-index settings switches it on for this session, this project or the account']);
  assert.deepEqual(from(await print('/session-index settings'), 'Session index settings').slice(0, 7), ['Session index settings',
    'Session index: off (default); session inherit; project inherit; global inherit',
    'Activity indexed: main sessions (default); session closed (One index for the whole account: set it on the global tab.); project closed (One index for the whole account: set it on the global tab.); global inherit',
    'Values of Activity indexed (not read: the session index is off in this session):', '- main sessions (default)', '- every session', '- none']);
  assert.equal(readdirSync(agentDir).some(name => name.startsWith(ROOT_NAME)), false, 'off: neither the index\'s directory nor a file of its settings was made');
  // On for the account: the run's own session has the tool, and says what it finds of the index.
  writeFileSync(join(agentDir, SWITCH_FILE), JSON.stringify({ version: 2, enabled: true }));
  const on = from(await print('/session-index'), 'Session index: on · global');
  assert.equal(on[1], 'State: on (global setting) · session_recall is offered');
  assert.equal(on[2], 'Indexes: the conversation of every session · the activity of main sessions');
  assert.ok(on.some(line => line.startsWith('Index: ')), on.join('\n'));
});

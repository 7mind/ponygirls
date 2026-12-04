import assert from 'node:assert/strict';
import test from 'node:test';
import { existsSync, mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join, resolve } from 'node:path';
import { createServer } from 'node:http';
import { once } from 'node:events';
import { fork } from 'node:child_process';
import * as sdk from '@earendil-works/pi-coding-agent';
import { createAssistantMessageEventStream, getCurrentTools } from '@earendil-works/pi-ai';
import { collectPonyEntries } from '@ponygirls/pi-ui';
import { resolveProject } from '../../ponygirls-inbox/src/project.ts';
import { digest } from '../src/evidence.ts';
import { JournalStore } from '../src/store.ts';

const usage = { input: 1, output: 1, cacheRead: 0, cacheWrite: 0, totalTokens: 2, cost: { input: 0, output: 0, cacheRead: 0, cacheWrite: 0, total: 0 } };
const SHARED_SETTINGS_RELEASE_DELAY_MS = 200;
async function eventually(check) {
  const deadline = Date.now() + 5000;
  while (!check()) { if (Date.now() > deadline) throw new Error('Fixture state deadline'); await new Promise(r => setTimeout(r, 10)); }
}
async function fixture(t, beside = []) {
  const directory = mkdtempSync(join(tmpdir(), 'historian-host-'));
  const agentDir = join(directory, 'agent'); const cwd = join(directory, 'project');
  mkdirSync(agentDir); mkdirSync(cwd);
  const previous = process.env.PI_CODING_AGENT_DIR; process.env.PI_CODING_AGENT_DIR = agentDir;
  const settings = sdk.SettingsManager.inMemory({ compaction: { enabled: false }, retry: { enabled: false } });
  const loader = new sdk.DefaultResourceLoader({ cwd, agentDir, settingsManager: settings,
    additionalExtensionPaths: [process.env.PI_HISTORIAN_SUBAGENTS_EXTENSION ?? resolve(import.meta.dirname, '../../ponygirls-subagents/index.ts'),
      process.env.PI_HISTORIAN_EXTENSION ?? resolve(import.meta.dirname, '../index.ts')], extensionFactories: beside, noSkills: true, noThemes: true, noContextFiles: true, noPromptTemplates: true });
  await loader.reload(); assert.deepEqual(loader.getExtensions().errors, []);
  const runtime = await sdk.ModelRuntime.create({ authPath: join(agentDir, 'auth.json'), modelsPath: null, refreshOnCreate: false });
  const calls = { main: [], historian: [] }; let holding = false; const pending = [];
  for (const provider of ['main', 'historian']) runtime.registerProvider(provider, {
    api: 'openai-completions', apiKey: 'fixture-only', baseUrl: 'http://fixture.invalid',
    models: [{ id: 'scripted', name: 'Scripted', reasoning: false, input: ['text'], cost: { input: 0, output: 0, cacheRead: 0, cacheWrite: 0 }, contextWindow: 100000, maxTokens: 8192 }],
    streamSimple(model, context, options) {
      calls[provider].push(structuredClone(context));
      let text = 'Synthetic main response';
      if (provider === 'historian') {
        const body = context.messages.find(m => m.role === 'user').content;
        const payload = JSON.parse(typeof body === 'string' ? body : body.map(c => c.text).join(''));
        const selected = payload.evidence.find(e => e.text.includes('EXPERIMENT_'));
        text = JSON.stringify({ proposals: selected === undefined ? [] : [{ episodeId: null, expectedRevision: 0, title: 'Synthetic experiment', kind: 'experiment', status: 'ongoing',
          claims: [{ section: 'objective', basis: 'reported', text: 'Controlled synthetic experiment', evidence: [selected.ref] }] }] });
      }
      const stream = createAssistantMessageEventStream(); let finished = false;
      const finish = () => {
        if (finished) return; finished = true;
        const message = { role: 'assistant', content: [{ type: 'text', text }], api: model.api, provider: model.provider, model: model.id, usage,
          stopReason: options.signal.aborted ? 'aborted' : 'stop', timestamp: Date.now() };
        stream.push({ type: 'start', partial: message }); stream.push({ type: 'done', reason: message.stopReason, message }); stream.end();
      };
      if (provider === 'historian' && holding) { pending.push(finish); options.signal.addEventListener('abort', finish, { once: true }); }
      else queueMicrotask(finish);
      return stream;
    },
  });
  const manager = sdk.SessionManager.create(cwd, join(directory, 'sessions'));
  const { session } = await sdk.createAgentSession({ cwd, agentDir, modelRuntime: runtime, model: runtime.getModel('main', 'scripted'), thinkingLevel: 'off',
    settingsManager: settings, resourceLoader: loader, sessionManager: manager, tools: [] });
  const errors = []; await session.bindExtensions({ mode: 'rpc', onError: e => errors.push(e) });
  t.after(async () => {
    await session.prompt('/historian off');
    await session.extensionRunner.emit({ type: 'session_shutdown', reason: 'quit' });
    await session.abort(); session.dispose();
    if (previous === undefined) delete process.env.PI_CODING_AGENT_DIR; else process.env.PI_CODING_AGENT_DIR = previous;
    rmSync(directory, { recursive: true, force: true });
  });
  const project = resolveProject(cwd);
  const journalDir = join(agentDir, 'historian', 'projects', digest(project));
  const database = join(journalDir, 'journal.sqlite');
  const revisions = () => {
    if (!existsSync(database)) return [];
    const store = new JournalStore(database, project); try { return store.recent(100); } finally { store.close(); }
  };
  return { session, manager, calls, errors, database, journalDir, cwd, agentDir, revisions, hold: () => { holding = true; }, release: () => { holding = false; for (const finish of pending.splice(0)) finish(); } };
}

test('real Pi: explicit opt-in, outside-project shared publication, reload and disabled intervals', { timeout: 20000 }, async t => {
  const f = await fixture(t);
  await f.session.prompt('EXPERIMENT_BEFORE_ENABLE');
  assert.equal(existsSync(f.database), false); assert.equal(f.calls.historian.length, 0);
  await f.session.prompt('/historian on');
  assert.equal(f.calls.historian.length, 0, 'no model fallback');
  await f.session.prompt('/historian model historian scripted off');
  await f.session.prompt('/historian on');
  await f.session.prompt('EXPERIMENT_AUTHORIZED password="SECRET_SENTINEL"');
  await eventually(() => f.revisions().length === 1);
  const first = f.revisions()[0]; const source = f.manager.getEntries().find(e => e.type === 'message' && JSON.stringify(e.message.content).includes('EXPERIMENT_AUTHORIZED'));
  assert.ok(source); assert.equal(first.owner, f.manager.getSessionId());
  assert.ok(!f.journalDir.startsWith(f.cwd + '/'));
  const sent = JSON.stringify(f.calls.historian);
  assert.doesNotMatch(sent, /EXPERIMENT_BEFORE_ENABLE|SECRET_SENTINEL/);
  for (const context of f.calls.historian) assert.deepEqual(getCurrentTools(context.messages), []);
  await f.session.prompt('/historian off');
  const callsBefore = f.calls.historian.length;
  await f.session.prompt('EXPERIMENT_DISABLED_INTERVAL');
  await f.session.reload();
  await f.session.prompt('EXPERIMENT_DISABLED_RELOAD');
  assert.equal(f.calls.historian.length, callsBefore);
  await f.session.prompt('/historian on');
  await f.session.prompt('EXPERIMENT_AFTER_RELOAD');
  await eventually(() => f.revisions().length === 2);
  assert.doesNotMatch(JSON.stringify(f.calls.historian), /EXPERIMENT_DISABLED_INTERVAL|EXPERIMENT_DISABLED_RELOAD/);
  const markdown = readFileSync(join(f.journalDir, 'journal.md'), 'utf8');
  assert.doesNotMatch(markdown, /Subagent history feed unavailable/, 'real subagents bridge is attached before Historian');
  assert.match(markdown, new RegExp(`entry ${source.id}`));
  assert.match(markdown, /SHA-256/); assert.deepEqual(f.errors, []);
});

test('real Pi: managed model/root and default model inherit preserve writable preferences and consent', { timeout: 20000 }, async t => {
  const f = await fixture(t);
  const managed = JSON.stringify({ version: 1, journalRoot: join(f.agentDir, 'custom-journals'), model: { provider: 'historian', id: 'scripted', thinking: 'off' } });
  const managedPath = join(f.agentDir, 'historian-defaults.json'); writeFileSync(managedPath, managed);
  await f.session.reload();
  await f.session.prompt('EXPERIMENT_MANAGED_BUT_OFF'); assert.equal(f.calls.historian.length, 0);
  await f.session.prompt('/historian default on');
  const preferences = () => JSON.parse(readFileSync(join(f.agentDir, 'historian.json'), 'utf8'));
  assert.equal(Object.hasOwn(preferences(), 'model'), false, 'enabling must not materialize inherited model');
  await f.session.prompt('/historian default model main scripted off'); assert.equal(preferences().model.provider, 'main');
  await f.session.prompt('/historian default model inherit'); assert.equal(Object.hasOwn(preferences(), 'model'), false);
  await f.session.prompt('EXPERIMENT_MANAGED_ROOT');
  const database = join(f.agentDir, 'custom-journals', 'projects', digest(resolveProject(f.cwd)), 'journal.sqlite');
  const revisions = () => {
    if (!existsSync(database)) return [];
    const store = new JournalStore(database, resolveProject(f.cwd)); try { return store.recent(10); } finally { store.close(); }
  };
  await eventually(() => revisions().length === 1);
  assert.equal(existsSync(f.database), false, 'stable lease does not create an old-root journal');
  assert.doesNotMatch(JSON.stringify(f.calls.historian), /EXPERIMENT_MANAGED_BUT_OFF/);
  assert.equal(readFileSync(managedPath, 'utf8'), managed);
  assert.deepEqual(f.errors, []);
});

test('real Pi: OFF aborts a running worker and prevents its publication; pending work resumes only on explicit enable', { timeout: 20000 }, async t => {
  const f = await fixture(t);
  await f.session.prompt('/historian model historian scripted off'); await f.session.prompt('/historian on');
  f.hold(); await f.session.prompt('EXPERIMENT_CANCELLED');
  await eventually(() => f.calls.historian.length === 1);
  await f.session.prompt('/historian off'); f.release();
  assert.deepEqual(f.revisions(), []);
  await f.session.prompt('EXPERIMENT_OFF');
  await f.session.prompt('/historian on');
  await eventually(() => f.revisions().length === 1);
  assert.doesNotMatch(JSON.stringify(f.calls.historian), /EXPERIMENT_OFF/);
  assert.deepEqual(f.errors, []);
});

test('real Pi: separate Chronicle command approval uploads only new summaries and survives reload without backfill', { timeout: 20000 }, async t => {
  const f = await fixture(t), received = [];
  const server = createServer(async (req, res) => {
    let body = ''; for await (const chunk of req) body += chunk;
    const payload = JSON.parse(body); received.push(payload);
    res.end(JSON.stringify({ requestId: payload.requestId, sessionId: '00000000-0000-4000-8000-000000000001', revision: payload.expectedRevision + 1, jobId: '00000000-0000-4000-8000-000000000002' }));
  });
  server.listen(0, '127.0.0.1'); await once(server, 'listening');
  t.after(() => new Promise(resolve => { server.closeAllConnections(); server.close(resolve); }));
  const token = join(f.agentDir, 'chronicle-token'); writeFileSync(token, 'synthetic-chronicle-secret-'.repeat(3), { mode: 0o600 });
  await f.session.prompt('/historian model historian scripted off'); await f.session.prompt('/historian on');
  await f.session.prompt('EXPERIMENT_BEFORE_UPLOAD'); await eventually(() => f.revisions().length === 1);
  await f.session.prompt(`/historian chronicle configure http://127.0.0.1:${server.address().port} ${token}`);
  const config = () => JSON.parse(readFileSync(join(f.agentDir, 'historian-chronicle.json'), 'utf8'));
  assert.equal(config().enabled, false); assert.equal(config().tokenHash, null);
  await f.session.prompt('/historian chronicle on'); assert.equal(config().enabled, true);
  assert.equal(received.length, 0);
  await f.session.prompt('EXPERIMENT_WITH_UPLOAD'); await eventually(() => received.length === 1);
  assert.equal(received[0].source.format, 'Historian');
  assert.doesNotMatch(JSON.stringify(received), /EXPERIMENT_BEFORE_UPLOAD|EXPERIMENT_WITH_UPLOAD|synthetic-chronicle-secret/);
  await f.session.prompt('/historian chronicle off'); await f.session.prompt('EXPERIMENT_UPLOAD_DISABLED');
  await eventually(() => f.revisions().length === 3);
  await f.session.prompt('/historian chronicle on'); await f.session.reload();
  await f.session.prompt('/historian chronicle status');
  assert.equal(received.length, 1, 'restart/reenablement must not discover disabled historical summaries');
  assert.deepEqual(f.errors, []);
});

test('real Pi: an overview extension loaded beside it collects the entry; its actions are commands of the session', { timeout: 20000 }, async t => {
  const seen = [];
  const overview = pi => {
    pi.registerCommand('overview', { description: 'Collect the entries', handler: async (_args, ctx) => {
      const commands = new Set(pi.getCommands().filter(command => command.source === 'extension').map(command => command.name));
      for (const entry of collectPonyEntries(pi.events)) {
        seen.push({ id: entry.id, unregistered: entry.actions.filter(action => !commands.has(action.command.split(' ')[0])), summary: entry.summary(ctx) });
      }
    } });
  };
  const f = await fixture(t, [overview]);
  await f.session.prompt('/overview');
  assert.deepEqual(f.errors, []);
  const historian = seen.find(entry => entry.id === 'historian');
  assert.deepEqual(historian.unregistered, []);
  assert.deepEqual(historian.summary.state, { text: 'off · global', state: 'settled' });
  assert.deepEqual(historian.summary.facts.map(group => group.map(fact => fact.label)), [['State', 'Activity']]);
  await f.session.prompt('/historian model historian scripted off');
  await f.session.prompt('/historian on');
  seen.length = 0; await f.session.prompt('/overview');
  assert.deepEqual(seen.find(entry => entry.id === 'historian').summary.state, { text: 'on · session', state: 'ok' });
});

test('real Pi: independent session processes share settings and publish both owners without ownership errors', { timeout: 30000 }, async t => {
  const directory = mkdtempSync(join(tmpdir(), 'historian-two-hosts-'));
  mkdirSync(join(directory, 'agent')); mkdirSync(join(directory, 'project'));
  const model = { provider: 'historian', id: 'scripted', thinking: 'off' };
  writeFileSync(join(directory, 'agent', 'historian.json'), JSON.stringify({ version: 2, enabled: true, enabledGeneration: 1, model, approvedModel: model }), { mode: 0o600 });
  const children = [];
  t.after(async () => {
    for (const child of children) if (child.exitCode === null && child.signalCode === null) {
      const exited = once(child, 'exit'); child.kill('SIGKILL'); await exited;
    }
    rmSync(directory, { recursive: true, force: true });
  });
  const spawn = (file, args) => {
    const child = fork(new URL(file, import.meta.url), args, { stdio: ['ignore', 'ignore', 'inherit', 'ipc'] });
    children.push(child);
    const exited = once(child, 'exit');
    const next = () => Promise.race([once(child, 'message').then(([value]) => value),
      exited.then(([code, signal]) => { throw new Error(`SDK fixture exited before response: ${code}/${signal}`); })]);
    return { child, exited, next };
  };
  const first = spawn('./fixtures/sdk-session-child.mjs', [directory, 'EXPERIMENT_FIRST_SESSION']);
  const second = spawn('./fixtures/sdk-session-child.mjs', [directory, 'EXPERIMENT_SECOND_SESSION']);
  const [a, b] = await Promise.all([first.next(), second.next()]);
  assert.equal(a.prepared, true); assert.equal(b.prepared, true); assert.notEqual(a.sessionId, b.sessionId);
  const holder = spawn('./fixtures/settings-lock-child.mjs', [directory, 'global', 'hold', 'settings-holder']);
  assert.deepEqual(await holder.next(), { holding: true });
  const bound = Promise.all([first.next(), second.next()]);
  first.child.send('bind'); second.child.send('bind');
  const release = setTimeout(() => writeFileSync(join(directory, 'release-holder'), ''), SHARED_SETTINGS_RELEASE_DELAY_MS);
  t.after(() => clearTimeout(release));
  for (const value of await bound) {
    assert.equal(value.bound, true, JSON.stringify(value)); assert.equal(value.baseline, true, JSON.stringify(value));
    assert.deepEqual(value.errors, []); assert.deepEqual(value.notifications.filter(n => n.type === 'error'), []);
    assert.ok(value.notifications.some(n => n.message.includes('Error: none')));
  }
  assert.equal((await holder.exited)[0], 0);
  const published = Promise.all([first.next(), second.next()]);
  first.child.send('capture'); second.child.send('capture');
  for (const value of await published) {
    assert.equal(value.published, true, JSON.stringify(value)); assert.ok(value.providerAdmissions > 0);
    assert.ok(value.revisionOwners.length > 0); assert.ok(value.revisionOwners.every(owner => owner === value.sessionId));
    assert.deepEqual(value.errors, []); assert.deepEqual(value.notifications.filter(n => n.type === 'error'), []);
    assert.ok(value.notifications.some(n => n.message.includes('Error: none')));
  }
  first.child.send('shutdown'); second.child.send('shutdown');
  assert.equal((await first.exited)[0], 0); assert.equal((await second.exited)[0], 0);
});

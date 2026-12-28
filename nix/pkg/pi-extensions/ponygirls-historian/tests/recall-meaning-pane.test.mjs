// The fact `Hybrid` of the status pane: what the session holds of the mode hybrid of historian_recall, shown as it
// is. The pane is opened by the command, as in the TUI; opening it reads nothing, asks nothing and writes nothing.
import assert from 'node:assert/strict';
import test from 'node:test';
import { lstatSync, mkdirSync, readdirSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import { SEARCH_SETTINGS_FILE, SearchSettingsError } from '@ponygirls/pi-search';
import { PLAIN_THEME } from '@ponygirls/pi-ui';
import { resolveProject } from '../../ponygirls-inbox/src/project.ts';
import { systemSemanticPorts } from '../src/journal-hybrid.ts';
import { DEFAULT_FOCUS, PreferenceStore } from '../src/preferences.ts';
import { HistorianPane, REFRESH_MS } from '../src/pane.ts';
import { meaningFact } from '../src/presentation.ts';
import { ScriptedService, instance, journalDirectory, journalIn, manualClock, scratch, watchedPorts, watchedSemantic, withoutSettings } from './recall-fixtures.mjs';

const HOST = 'embed.example.net';
/** Settings that the engine's reader accepts, with everything in them that a pane must not show. */
const SERVICE = JSON.stringify({ version: 1, embedding: {
  operationUrl: `https://${HOST}:8443/v1/embeddings?api-version=7&signature=QUERYSECRET`, credentialFile: '/run/secrets/embedding-key-file',
  manifestUrl: `https://${HOST}:8443/v1/manifest?signature=QUERYSECRET`, model: null, revision: null, dimensions: null, sendDimensions: null,
  queryPrefix: null, documentPrefix: null, normalization: null, deadlineMs: 30000, maxBatch: 16, maxInputBytes: 8192, maxRequestBytes: 1048576, maxResponseBytes: 8388608 } });
// The port with its colon: the bare digits can occur in the project's hex hash, which the status text shows.
const NEVER_SHOWN = ['QUERYSECRET', 'embedding-key-file', '/run/secrets', ':8443', '/v1/', 'api-version', 'signature', 'https:'];
const REFUSED = 'the search settings are refused: the file is no JSON in UTF-8';
const NO_SERVICE = 'unavailable · no embedding service is configured (programs.pi.search.embedding)';
const MODEL = { provider: 'fixture', id: 'scripted', thinking: 'off' };
const KEYS = { matches: (data, action) => data === '\x1b' && action === 'tui.select.cancel' };
const ESCAPE = '\x1b', WIDE = 400;
const hybrid = query => ({ action: 'find', mode: 'hybrid', query });

/** An agent directory and a project with a journal of two episodes; Historian is off. */
function place(t) {
  const directory = scratch(t, 'recall-meaning-pane');
  const agentDir = join(directory, 'agent'), cwd = join(directory, 'project');
  mkdirSync(agentDir); mkdirSync(cwd);
  new PreferenceStore(join(agentDir, 'historian.json')).write({ enabled: false, model: MODEL, focus: DEFAULT_FOCUS });
  const journal = journalIn(t, journalDirectory(agentDir, cwd), resolveProject(cwd));
  journal.begin('an-earlier-session', 'Gateway restart', ['The HTTPServer was restarted at noon', 'The restart cleared the queue of pending jobs']);
  journal.begin('an-earlier-session', 'Disk pressure', ['The disk of the build host filled up overnight']);
  return { agentDir, cwd, journal };
}
/** Every file under a directory with its size and the time it was last written. */
function filesOf(directory) {
  return readdirSync(directory, { recursive: true }).sort().map(name => { const { size, mtimeMs } = lstatSync(join(directory, name)); return [name, size, mtimeMs]; });
}
/** The facts of a rendered status pane, by label, each value on one line. */
const factsOf = lines => Object.fromEntries(lines.flatMap(line => { const fact = /^ {2}(\S+(?: \S+)*) {2,}(.*\S) *$/.exec(line); return fact === null ? [] : [[fact[1], fact[2]]]; }));
/**
 * The status pane of a session, opened by the command as the TUI opens it and closed again: its lines at each of
 * `widths`, and its complete text behind `d`. The session is one of print mode before and after.
 */
async function paneOf(session, widths = [WIDE]) {
  const panes = [];
  const { mode, hasUI } = session.ctx;
  Object.assign(session.ctx, { mode: 'tui', hasUI: true });
  session.ctx.ui.custom = factory => new Promise(resolve => { panes.push(factory({ terminal: { rows: 60 }, requestRender() {} }, PLAIN_THEME, KEYS, () => resolve())); });
  try {
    const showing = session.command('status');
    assert.equal(panes.length, 1, 'the command opens the pane');
    const frames = widths.map(width => panes[0].render(width).map(line => line.trimEnd()));
    panes[0].handleInput('d');
    const details = panes[0].render(WIDE).map(line => line.trimEnd());
    panes[0].handleInput(ESCAPE);
    await showing;
    return { frames, details, facts: factsOf(frames.at(-1)) };
  } finally {
    Object.assign(session.ctx, { mode, hasUI });
    delete session.ctx.ui.custom;
  }
}

test('the fact says each state of the mode in its words and its colour, and shows the host only where one is known', () => {
  const said = meaning => { const { label, value } = meaningFact(meaning); assert.equal(label, 'Hybrid'); return [value.map(({ text }) => text).join(' · '), value.map(({ state }) => state === undefined ? 'plain' : state)]; };
  const available = status => ({ kind: 'available', host: HOST, status });
  assert.deepEqual(said({ kind: 'unavailable', fault: null }), [NO_SERVICE, ['settled', 'plain']]);
  assert.deepEqual(said({ kind: 'unavailable', fault: REFUSED }), [`unavailable · ${REFUSED}`, ['attention', 'attention']]);
  assert.deepEqual(said(available({ kind: 'unused' })), [`available · ${HOST} · not used in this session`, ['ok', 'plain', 'plain']]);
  assert.deepEqual(said(available({ kind: 'open', last: { kind: 'none' } })), [`available · ${HOST} · opened`, ['ok', 'plain', 'plain']]);
  assert.deepEqual(said(available({ kind: 'open', last: { kind: 'ranked', pending: 0, unindexed: 0 } })), [`available · ${HOST} · the last find was ranked`, ['ok', 'plain', 'plain']]);
  assert.deepEqual(said(available({ kind: 'open', last: { kind: 'ranked', pending: 3, unindexed: 0 } })), [`available · ${HOST} · the last find was ranked · 3 passages pending`, ['ok', 'plain', 'plain', 'plain']]);
  assert.deepEqual(said(available({ kind: 'open', last: { kind: 'ranked', pending: 1234, unindexed: 2 } }))[0], `available · ${HOST} · the last find was ranked · 1,234 passages pending · 2 episodes unindexed`);
  assert.deepEqual(said(available({ kind: 'open', last: { kind: 'refused', refusal: 'find refused: no' } })), [`available · ${HOST} · the last find was refused (find refused: no)`, ['ok', 'plain', 'attention']]);
  assert.deepEqual(said(available({ kind: 'failed', reason: 'broken' })), ['failed · broken · refused until the next session', ['error', 'error', 'plain']]);
  assert.deepEqual(said({ kind: 'available', host: null, status: { kind: 'unused' } }), ['available · not used in this session', ['ok', 'plain']]);
});

test('a pane that shows a fault of the Historian shows that fault alone, and a pane that is given nothing of the mode has no fact of it', () => {
  const host = { theme: PLAIN_THEME, keys: KEYS, rows: () => 40, requestRender() {}, close() {} };
  const fault = { status: { kind: 'fault', message: 'the preferences cannot be read' }, text: 'Historian ERROR', home: '/home/u', nowMs: 0 };
  const lines = content => {
    const pane = new HistorianPane({ tab: 'status', status: content, journal: () => null, session: 'root', now: () => 0, refreshEveryMs: REFRESH_MS, ...host });
    try { return pane.render(WIDE).map(line => line.trimEnd()); } finally { pane.dispose(); }
  };
  assert.deepEqual(lines({ ...fault, meaning: { kind: 'unavailable', fault: null } }), lines(fault));
  assert.equal(lines(fault).some(line => line.includes('Hybrid')), false);
});

test('in a session the fact follows what the session holds: no service, refused settings, a service unused, a find ranked, a find refused, a failure', async t => {
  // No settings for a service, and settings that the reader refuses.
  {
    const { agentDir, cwd } = place(t);
    const session = await instance(t, { agentDir, cwd, sessionId: 'root', ports: watchedPorts(manualClock()).ports, semantic: withoutSettings() });
    const { facts } = await paneOf(session);
    assert.equal(facts.Hybrid, NO_SERVICE);
    assert.deepEqual(Object.keys(facts).slice(-2), ['Attempts', 'Hybrid'], 'the fact stands last, after what the pane showed before');
    await session.shutdown();
  }
  {
    const { agentDir, cwd } = place(t);
    const semantic = watchedSemantic(new SearchSettingsError({ kind: 'not-json' }), manualClock());
    const session = await instance(t, { agentDir, cwd, sessionId: 'root', ports: watchedPorts(manualClock()).ports, semantic: semantic.ports });
    assert.equal((await paneOf(session)).facts.Hybrid, `unavailable · ${REFUSED}`);
    assert.equal(semantic.settingsRead, 1);
    await session.shutdown();
  }
  // A service: unused, then a find that is ranked with passages pending, then one that is refused.
  {
    const { agentDir, cwd } = place(t);
    const clock = manualClock();
    const service = new ScriptedService(clock), semantic = watchedSemantic(service, clock);
    // One text a request, and a request takes most of a call's budget: the first find leaves passages without a vector.
    service.perRequest = 1; service.takes = 1500;
    const session = await instance(t, { agentDir, cwd, sessionId: 'root', ports: watchedPorts(clock).ports, semantic: { ...semantic.ports, host: () => HOST } });
    assert.equal((await paneOf(session)).facts.Hybrid, `available · ${HOST} · not used in this session`);
    assert.deepEqual([semantic.openings, service.requests], [0, []], 'the pane opens nothing and asks nothing');

    await session.recall(hybrid('reboot web daemon'));
    const [pending, unindexed] = / the last find was ranked with (\d+) passages pending and (\d+) episodes unindexed\.$/.exec(await session.status()).slice(1).map(Number);
    assert.ok(pending > 0 && unindexed === 0, `${pending} passages pending, ${unindexed} episodes unindexed`);
    assert.equal((await paneOf(session)).facts.Hybrid, `available · ${HOST} · the last find was ranked · ${pending} passages pending`);

    service.fail('documents', { kind: 'status', status: 503 }, 1);
    await assert.rejects(session.recall(hybrid('reboot web daemon')));
    const refusal = "find refused: the embedding service failed a request for the journal's texts (status); the engine asks it again after its wait";
    assert.equal((await paneOf(session)).facts.Hybrid, `available · ${HOST} · the last find was refused (${refusal})`);
    await session.shutdown();
  }
  // The engine's half cannot be opened: failed until the next session, which is as a session that has not used the mode.
  {
    const { agentDir, cwd } = place(t);
    const clock = manualClock();
    const semantic = watchedSemantic(new ScriptedService(clock), clock);
    semantic.failure = name => name === 'open' ? new Error('SYNTHETIC_FAILURE at the opening') : null;
    const session = await instance(t, { agentDir, cwd, sessionId: 'root', ports: watchedPorts(clock).ports, semantic: semantic.ports });
    await assert.rejects(session.recall(hybrid('reboot web daemon')));
    assert.equal((await paneOf(session)).facts.Hybrid, 'failed · SYNTHETIC_FAILURE at the opening · refused until the next session');
    await session.shutdown(); await session.start();
    assert.equal((await paneOf(session)).facts.Hybrid, 'available · not used in this session', 'ports that keep no host show none');
    await session.shutdown();
  }
  // The text index fails in the session: the mode is refused until the next one, whether a find of it was tried or not.
  {
    const { agentDir, cwd } = place(t);
    const clock = manualClock();
    const index = watchedPorts(clock), service = new ScriptedService(clock), semantic = watchedSemantic(service, clock);
    index.failure = name => name === 'open' ? new Error('SYNTHETIC_INDEX_FAILURE') : null;
    const session = await instance(t, { agentDir, cwd, sessionId: 'root', ports: index.ports, semantic: { ...semantic.ports, host: () => HOST } });
    assert.equal((await paneOf(session)).facts.Hybrid, `available · ${HOST} · not used in this session`, 'before anything asked for the index');
    await assert.rejects(session.recall(hybrid('reboot web daemon')), /mode hybrid needs the search index, which failed in this session \(Error: SYNTHETIC_INDEX_FAILURE\)/);
    assert.equal((await paneOf(session)).facts.Hybrid, 'failed · the search index failed in this session (Error: SYNTHETIC_INDEX_FAILURE) · refused until the next session');
    assert.match(await session.status(), /\nRecall search index: failed \(Error: SYNTHETIC_INDEX_FAILURE\)\. [^\n]* Search by meaning: not used in this session\.$/, 'the status text is the landed one');
    assert.deepEqual([semantic.openings, service.requests], [0, []]);
    await session.shutdown();
  }
});

test('the fact is display only: opening the pane reads no settings, opens nothing, asks no service, writes no file, and leaves the other facts and the status text as they are', async t => {
  const { agentDir, cwd } = place(t);
  const clock = manualClock();
  const service = new ScriptedService(clock), semantic = watchedSemantic(service, clock);
  const session = await instance(t, { agentDir, cwd, sessionId: 'root', ports: watchedPorts(clock).ports, semantic: semantic.ports });
  await session.recall(hybrid('reboot web daemon'));
  const status = await session.status();
  const before = { files: filesOf(agentDir), asked: [semantic.settingsRead, semantic.openings, { ...semantic.calls }, [...service.requests]], entries: session.entries.length, notices: session.notices.length };
  const first = await paneOf(session, [60, 100, WIDE]);
  const second = await paneOf(session, [60, 100, WIDE]);
  assert.deepEqual(second, first, 'the pane is the same when it is opened again');
  assert.deepEqual({ files: filesOf(agentDir), asked: [semantic.settingsRead, semantic.openings, { ...semantic.calls }, [...service.requests]], entries: session.entries.length, notices: session.notices.length }, before);
  assert.equal(await session.status(), status);
  // The complete text behind `d` is the status text, without a line of the fact.
  assert.equal(first.details.some(line => line.includes('Hybrid')), false);
  await session.shutdown();
});

test('of the embedding service the pane shows the host name and nothing else: no port, path or query of its address, and nothing of its key file', async t => {
  const { agentDir, cwd } = place(t);
  writeFileSync(join(agentDir, SEARCH_SETTINGS_FILE), SERVICE);
  const semantic = systemSemanticPorts(agentDir);
  assert.equal(semantic.host(), null, 'no host before the settings are read');
  const session = await instance(t, { agentDir, cwd, sessionId: 'root', ports: watchedPorts(manualClock()).ports, semantic });
  assert.equal(semantic.host(), HOST);
  const { frames, details, facts } = await paneOf(session, [60, 100, WIDE]);
  assert.equal(facts.Hybrid, `available · ${HOST} · not used in this session`);
  const shown = [...frames.flat(), ...details, await session.status()].join('\n');
  for (const secret of NEVER_SHOWN) assert.equal(shown.includes(secret), false, secret);
  await session.shutdown();

  // Settings that are refused: the next reading keeps no host of the one before, and the reason holds nothing of an address.
  for (const [content, reason] of [['{"version":1,"embedding":', REFUSED],
    [SERVICE.replaceAll(`https://${HOST}`, `https://USERNAME7:USERSECRET@${HOST}`), 'the search settings are refused: the embedding client refuses the configuration (configuration: operation-url)']]) {
    writeFileSync(join(agentDir, SEARCH_SETTINGS_FILE), content);
    await session.start();
    assert.equal(semantic.host(), null);
    const refused = await paneOf(session);
    assert.equal(refused.facts.Hybrid, `unavailable · ${reason}`);
    const text = [...refused.frames.flat(), ...refused.details, await session.status()].join('\n');
    for (const secret of [...NEVER_SHOWN, 'USERSECRET', 'USERNAME7', HOST]) assert.equal(text.includes(secret), false, secret);
    await session.shutdown();
  }
});

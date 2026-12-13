import { test, type TestContext } from 'node:test';
import assert from 'node:assert/strict';
import { appendFileSync, mkdirSync, mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { Collector } from '../src/collector.ts';
import { loadConfig, type UploadProtocol } from '../src/config.ts';
import { AGY_FALLBACK, AGY_FULL } from '../src/agy.ts';
import { parseTranscript } from '../src/parsers.ts';
import { privacyPolicy } from '../src/privacy.ts';
import { HttpIngester, UploadError } from '../src/ingest.ts';
import { HttpUploader } from '../src/uploads.ts';
import { SqliteSpool } from '../src/spool.ts';
import { acceptingProgress, lateClock, noGit, syntheticSecrets } from './helpers.ts';
import { FakeChronicle } from './fake-server.ts';
import { SourceFormat } from '../../generated/typescript/chronicle/api/SourceFormat.js';

const conversation = '8801fc08-53e7-4aeb-97ca-4690a5d30268';
const time = '2026-03-19T13:22:05.321Z';
const localSecret = 'synthetic-credential-in-tool-args';
const user = { step_index: 0, type: 'USER_INPUT', created_at: time, content: '<USER_REQUEST>Explain the λ counter.</USER_REQUEST>\n<ADDITIONAL_METADATA>not the user\'s text</ADDITIONAL_METADATA>' };
const planner = { step_index: 3, type: 'PLANNER_RESPONSE', created_at: '2026-03-19T13:22:08.001Z', content: 'I’ll inspect it.', tool_calls: [{ name: 'inspect', args: { path: 'example', api_key: localSecret } }] };
const tool = { step_index: 4, type: 'GENERIC', status: 'DONE', content: 'Created At: 13:22:08\nCompleted At: 13:22:09\ncounter = 7' };
const internal = { step_index: 5, type: 'SYSTEM_MESSAGE', content: 'internal note', cwd: '/unverified/workspace', model: 'not an asserted model', media: [{ mime_type: 'image/png', uri: 'file:///unopened/fixture' }] };
const log = (...steps: object[]) => steps.map(step => JSON.stringify(step) + '\n').join('');

async function scene(t: TestContext, protocol: UploadProtocol) {
  const base = mkdtempSync(join(tmpdir(), 'chronicle-agy-'));
  const stateDir = join(base, 'state');
  const server = new FakeChronicle();
  let spool = new SqliteSpool(stateDir);
  t.after(async () => { spool.close(); await server.close(); rmSync(base, { recursive: true }); });
  await server.start();
  const logs = join(base, '.config/yolo/example/agy/home/.gemini/antigravity-cli/brain', conversation, '.system_generated/logs');
  mkdirSync(logs, { recursive: true });
  const tokenFile = join(base, 'ingest'); writeFileSync(tokenFile, 'synthetic-token', { mode: 0o600 });
  let offline = false;
  const collector = (extra: object = {}) => {
    const config = loadConfig({ enabled: true, homeDir: base, stateDir, tokenFile, endpoint: server.url, quietMs: 0, uploadProtocol: protocol, discoverAgy: true, ...extra });
    const real = new HttpIngester(config);
    return new Collector(config, spool, { send: payload => offline ? Promise.reject(new UploadError('offline', true, false)) : real.send(payload) }, () => 0, lateClock, noGit, acceptingProgress, syntheticSecrets, new HttpUploader(config));
  };
  return { base, server, logs, collector, write: (name: string, value: string) => writeFileSync(join(logs, name), value),
    restart() { spool.close(); spool = new SqliteSpool(stateDir); },
    setOffline(value: boolean) { offline = value; server.failOpen = value; }, exclude: () => spool.exclude('/some/private/worktree') };
}

test('parses Antigravity steps, preserves raw records, and does not infer a workspace', () => {
  const path = `/synthetic/brain/${conversation}/.system_generated/logs/transcript_full.jsonl`;
  const policy = privacyPolicy({ fieldNames: [], textPatterns: [] });
  const parsed = parseTranscript('agy', Buffer.from(log(user, planner, tool, internal)), path, policy);
  assert.equal(parsed.producerId, conversation);
  assert.deepEqual(parsed.messages.map(m => [m.role, m.text, m.timestamp, m.recordIndex]), [
    ['user', 'Explain the λ counter.', time, 0],
    ['assistant', 'I’ll inspect it.\ntool_call inspect {"path":"example","api_key":"[REDACTED]"}', planner.created_at, 1],
    ['toolResult', 'counter = 7', null, 2],
  ]);
  assert.deepEqual([parsed.metadata.title, parsed.metadata.startedAt, parsed.metadata.model, parsed.metadata.workdir], ['Explain the λ counter.', time, null, null]);
  assert.ok(parsed.raw.endsWith(log(internal)));
  assert.equal(parsed.redacted, true);
  assert.doesNotMatch(parsed.raw, new RegExp(localSecret));
  assert.throws(() => parseTranscript('agy', Buffer.from('{}\n'), path, policy), /invalid-record/);
});

test('enabling Antigravity auto-discovery does not discard an existing Pi payload after its file is gone', async t => {
  const h = await scene(t, 'whole');
  const pi = join(h.base, '.pi/agent/sessions/project'); mkdirSync(pi, { recursive: true });
  const path = join(pi, 'session.jsonl');
  const note = 'Pi snapshot queued before the format opt-in';
  writeFileSync(path, log({ type: 'session', id: 'pi-offline' }, { type: 'message', id: 'm1', message: { role: 'user', content: note } }));
  h.setOffline(true);
  assert.equal((await h.collector({ discoverAgy: false }).runOnce(1)).pending, 1);
  const [existing] = h.collector().status().queue;
  assert.ok(existing);
  rmSync(path);
  h.restart(); h.setOffline(false);
  assert.equal((await h.collector({ discoverAgy: true }).runOnce(2)).uploaded, 1);
  assert.deepEqual(h.server.ingested, [existing.requestId]);
  assert.deepEqual(h.server.texts, [note]);
});

for (const protocol of ['parts', 'whole'] as const) {
  test(`${protocol}: disabling Agy auto-discovery prevents queued automatic uploads without disrupting an explicit Agy root`, async t => {
    const h = await scene(t, protocol);
    h.write(AGY_FULL, log(user));
    const brain = join(h.base, 'other-brain');
    const explicit = join(brain, conversation, '.system_generated/logs'); mkdirSync(explicit, { recursive: true });
    const note = 'This transcript was expressly configured';
    writeFileSync(join(explicit, AGY_FULL), log({ ...user, content: note }));
    const roots = [{ id: 'intentional', format: 'agy', path: brain }];
    h.setOffline(true); h.server.supportsUploads = false;
    assert.equal((await h.collector({ roots }).runOnce(1)).pending, 2);
    const status = h.collector({ roots }).status();
    const existing = (protocol === 'parts' ? status.uploads : status.queue).map(entry => entry.requestId);
    if (protocol === 'whole') rmSync(join(explicit, AGY_FULL)); // Must send the original payload, not reconstruct it.
    h.restart(); h.setOffline(false); h.server.supportsUploads = true;
    const resumed = await h.collector({ discoverAgy: false, roots }).runOnce(2);
    assert.deepEqual([resumed.pending, resumed.uploaded], [0, 1]);
    assert.deepEqual(h.server.texts, [note]);
    const accepted = protocol === 'parts' ? [...h.server.attempts.values()][0]?.open.requestId : h.server.ingested[0];
    assert.ok(accepted !== undefined && existing.includes(accepted));
  });

  test(`${protocol}: changing the preferred Antigravity log and rewriting it updates one head`, async t => {
    const h = await scene(t, protocol);
    h.write(AGY_FALLBACK, log(user));
    assert.equal((await h.collector().runOnce(1)).uploaded, 1);
    const initialHead = [...h.server.heads][0]; assert.ok(initialHead);
    const [key, first] = initialHead;
    h.write(AGY_FULL, log(user, planner, tool));
    assert.equal((await h.collector().runOnce(2)).uploaded, 1);
    assert.equal((await h.collector().runOnce(3)).uploaded, 0);
    const longer = { ...tool, content: 'counter = 812 and rewritten' };
    h.write(AGY_FULL, log(user, planner, longer));
    assert.equal((await h.collector().runOnce(4)).uploaded, 1);
    appendFileSync(join(h.logs, AGY_FULL), log(internal));
    assert.equal((await h.collector().runOnce(5)).uploaded, 1);
    assert.equal(h.server.heads.size, 1);
    assert.deepEqual([h.server.heads.get(key)?.sessionId, h.server.heads.get(key)?.revision, h.server.heads.get(key)?.messageCount], [first.sessionId, 4, 3]);
    assert.ok(h.server.texts.includes(longer.content));
    assert.doesNotMatch(h.server.texts.join('\n'), new RegExp(localSecret));
    if (protocol === 'parts') {
      const attempts = [...h.server.attempts.values()];
      assert.deepEqual(attempts.map(a => [a.open.source.format, a.open.source.producerSessionId, a.open.source.discoveryRootId]), Array(4).fill([SourceFormat.AntigravityCli, conversation, 'yolo:example']));
      assert.ok(attempts[2]?.open.base === undefined && attempts[3]?.open.base !== undefined);
    }
  });

  test(`${protocol}: Antigravity sessions respect profile, UUID and unknown-workspace exclusions, including queued replay`, async t => {
    const h = await scene(t, protocol);
    h.write(AGY_FULL, log(user, { ...internal, cwd: '/seemingly/allowed/workspace' }));
    const restrictions = [{ excludedYoloProfiles: ['example'] }, { exclusions: { sessions: [conversation] } }, { exclusions: { projects: ['/some/private/worktree'] } }];
    for (const [i, restriction] of restrictions.entries()) {
      const result = await h.collector(restriction).runOnce(i + 1);
      assert.deepEqual([result.scanned, result.enqueued, result.uploaded], [0, 0, 0]);
    }
    h.setOffline(true);
    const queued = await h.collector().runOnce(4);
    assert.deepEqual([queued.enqueued, queued.pending, queued.uploaded], [1, 1, 0]);
    h.restart();
    h.exclude(); h.setOffline(false);
    const before = h.server.requests.filter(r => r.startsWith('POST /api/ingest')).length;
    assert.equal(h.collector().status().heldRequests.length, 1);
    const held = await h.collector().runOnce(5);
    assert.deepEqual([held.pending, held.uploaded, held.scanned], [1, 0, 0]);
    assert.equal(h.server.requests.filter(r => r.startsWith('POST /api/ingest')).length, before);
  });
}

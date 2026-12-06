import assert from 'node:assert/strict';
import test from 'node:test';
import { mkdtempSync, rmSync } from 'node:fs';
import { join } from 'node:path';
import { tmpdir } from 'node:os';
import { DatabaseSync } from 'node:sqlite';
import { JournalStore } from '../src/store.ts';
import { MAX_BATCH_EVENTS } from '../src/model.ts';
import { digest, evidenceFromEntry } from '../src/evidence.ts';

const model = { provider: 'fixture', id: 'scripted', thinking: 'off' };
const context = digest('PRIVATE_FOCUS');
const completion = { outcome: 'failed', failure: 'invalid-proposals', endedAt: '2026-11-06T18:00:00Z', durationMs: 10, responseChars: 23, usage: null };
function fixture(t, memory) {
  const dir = mkdtempSync(join(tmpdir(), 'historian-attempts-'));
  const path = memory ? ':memory:' : join(dir, 'journal.sqlite');
  const store = new JournalStore(path, '/repo/.git');
  t.after(() => { store.close(); rmSync(dir, { recursive: true, force: true }); });
  const e = evidenceFromEntry('native', 'root', { type: 'message', id: 'e1', parentId: null, timestamp: '2026-11-06T17:59:00Z', message: { role: 'user', content: 'PRIVATE_EVIDENCE', timestamp: 1 } });
  store.capture('root', true, [], [e], []);
  return { store, path, batch: store.batch('root', MAX_BATCH_EVENTS) };
}

for (const memory of [true, false]) {
  test(`attempt receipts (${memory ? 'memory' : 'file'}): failure, recovery and privacy`, t => {
    const { store, batch } = fixture(t, memory);
    const first = store.beginAttempt(batch, { ...model, privateExtra: 'PRIVATE_CONFIG' }, 'v1', context);
    assert.equal(store.attemptSummary('root').running, 1);
    assert.throws(() => store.beginAttempt(batch, model, 'v1', context), /UNIQUE/);
    store.finishAttempt(first.id, { ...completion, responseBody: 'PRIVATE_RESPONSE', error: 'PRIVATE_ERROR',
      usage: { input: 5, output: 6, cacheRead: 0, cacheWrite: 0, totalTokens: 11, extra: 'PRIVATE_USAGE' } });
    const second = store.beginAttempt(batch, model, 'v1', context);
    assert.notEqual(second.id, first.id);
    store.finishAttempt(second.id, { ...completion, outcome: 'validated', failure: null });
    assert.deepEqual(store.attemptSummary('root'), { total: 2, running: 0, failed: 1, validated: 1, recovered: 1, cancelled: 0, interrupted: 0 });
    assert.deepEqual(store.attemptSummary('other'), { total: 0, running: 0, failed: 0, validated: 0, recovered: 0, cancelled: 0, interrupted: 0 });
    const receipts = store.attempts('root', 10);
    assert.deepEqual(receipts.map(a => a.id), [second.id, first.id]);
    assert.equal(receipts[1].failure, 'invalid-proposals'); assert.equal(receipts[1].contextDigest, context);
    assert.equal(receipts[1].batchId, batch.id); assert.equal(receipts[1].durationMs, 10);
    assert.doesNotMatch(JSON.stringify(receipts), /PRIVATE_/);
    assert.equal(store.pending('root'), 1, 'validated response does not imply publication');
    assert.throws(() => store.finishAttempt(first.id, completion), /finalized/);
    assert.throws(() => store.attempts('root', 0), /limit/);
    assert.throws(() => store.attempts('root', 101), /limit/);
  });
  test(`attempt receipts (${memory}): interruption is unknown, not fabricated failure or duration`, t => {
    const { store, batch } = fixture(t, memory);
    const first = store.beginAttempt(batch, model, 'v1', context);
    store.interruptAttempts('other'); assert.equal(store.attemptSummary('root').running, 1);
    store.interruptAttempts('root'); store.interruptAttempts('root');
    assert.deepEqual(store.attemptSummary('root'), { total: 1, running: 0, failed: 0, validated: 0, recovered: 0, cancelled: 0, interrupted: 1 });
    const [receipt] = store.attempts('root', 10);
    assert.equal(receipt.id, first.id); assert.equal(receipt.durationMs, null); assert.equal(receipt.failure, null);
    assert.equal(receipt.usage, null); assert.equal(store.pending('root'), 1);
  });
}

test('validation receipts copy only a rule of the contract and the number of a line, not arbitrary strings', t => {
  const { store, batch } = fixture(t, true);
  const { id } = store.beginAttempt(batch, model, 'v1', context);
  const detail = { rule: 'invalid-evidence-reference', path: 'line 4' };
  store.finishAttempt(id, { ...completion, validation: { ...detail, received: 'PRIVATE_RESPONSE' } });
  assert.deepEqual(store.attempts('root', 1)[0].validation, detail);

  const next = store.beginAttempt(batch, model, 'v1', context);
  for (const validation of [{ ...detail, path: 'line 4 PRIVATE_TEXT' }, { ...detail, path: '$.proposals[0].claims[0]' }, { ...detail, path: 'line 0' }, { ...detail, rule: 'PRIVATE_RULE' }]) {
    assert.throws(() => store.finishAttempt(next.id, { ...completion, validation }), /Invalid response validation diagnostic/);
  }
  assert.throws(() => store.finishAttempt(next.id, { ...completion, outcome: 'validated', failure: null, validation: detail }), /Invalid response validation diagnostic/);
  assert.throws(() => store.finishAttempt(next.id, { ...completion, failure: 'provider-error', validation: detail }), /Invalid response validation diagnostic/);
  assert.equal(store.attempts('root', 1)[0].outcome, 'running');
});

test('the project keeps at most ten recent validation details across sessions, separately from ordinary receipts', t => {
  const { store, path, batch } = fixture(t, false);
  const other = evidenceFromEntry('other-native', 'other', { type: 'message', id: 'other-e', parentId: null, timestamp: '2026-11-06T17:59:00Z', message: { role: 'user', content: 'Other session', timestamp: 1 } });
  const peer = new JournalStore(path, '/repo/.git'); t.after(() => peer.close());
  peer.capture('other', true, [], [other], []);
  const delayed = peer.beginAttempt(peer.batch('other', MAX_BATCH_EVENTS), model, 'v1', context);
  const details = { ...completion, validation: { rule: 'unknown-line', path: 'line 1' } };
  const failed = [];
  for (let n = 0; n < 11; n++) {
    const { id } = store.beginAttempt(batch, model, 'v1', context);
    store.finishAttempt(id, { ...details, endedAt: new Date(Date.parse(completion.endedAt) + n * 1000).toISOString() });
    failed.push(id);
  }
  // This response finishes last, despite an earlier admission and a wall-clock adjustment.
  peer.finishAttempt(delayed.id, { ...details, endedAt: '2026-11-06T17:59:59Z' });
  for (let n = 0; n < 11; n++) {
    const { id } = store.beginAttempt(batch, model, 'v1', context);
    store.finishAttempt(id, { ...completion, outcome: 'validated', failure: null, endedAt: '2026-11-06T18:02:00Z' });
  }
  store.close();
  const reopened = new JournalStore(path, '/repo/.git'); t.after(() => reopened.close());
  const persisted = [...reopened.attempts('root', 100), ...reopened.attempts('other', 100)];
  assert.deepEqual(persisted.filter(a => a.validation !== undefined).map(a => a.id), [...failed.slice(-9).reverse(), delayed.id]);
  assert.deepEqual(reopened.recentResponseFailures().map(a => a.id), [delayed.id, ...failed.slice(-9).reverse()]);
  assert.equal(reopened.attemptSummary('root').failed, 11);
  for (const id of failed.slice(0, 2)) {
    const receipt = persisted.find(a => a.id === id);
    assert.equal(receipt.failure, 'invalid-proposals'); assert.equal(receipt.responseChars, 23);
  }
});

test('file receipts persist across reopening and schema-1 migration preserves existing evidence', t => {
  const { store, path, batch } = fixture(t, false);
  store.close();
  const legacy = new DatabaseSync(path); legacy.exec('DROP TABLE attempts; DROP TABLE chronicle_outbox; DROP TABLE chronicle_heads; ALTER TABLE identity DROP COLUMN journal; PRAGMA user_version=1;'); legacy.close();
  const upgraded = new JournalStore(path, '/repo/.git'); t.after(() => upgraded.close());
  assert.deepEqual(upgraded.batch('root', MAX_BATCH_EVENTS), batch);
  const first = upgraded.beginAttempt(batch, model, 'v1', context);
  upgraded.finishAttempt(first.id, completion); upgraded.close();
  const reopened = new JournalStore(path, '/repo/.git'); t.after(() => reopened.close());
  assert.equal(reopened.attemptSummary('root').failed, 1);
  assert.equal(reopened.attempts('root', 1)[0].id, first.id);
  assert.deepEqual(reopened.batch('root', MAX_BATCH_EVENTS), batch);
});

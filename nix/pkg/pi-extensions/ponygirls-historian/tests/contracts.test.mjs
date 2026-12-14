import assert from 'node:assert/strict';
import test from 'node:test';
import { mkdtempSync, rmSync, statSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { DatabaseSync } from 'node:sqlite';
import { join } from 'node:path';
import { evidenceFromEntry } from '../src/evidence.ts';
import { JournalStore } from '../src/store.ts';
import { validateProposals, MAX_BATCH_CHARS, MAX_BATCH_EVENTS, MAX_CLAIMS_PER_PROPOSAL, MAX_CLAIM_CHARS, MAX_EPISODE_ID_CHARS, MAX_PROPOSALS, MAX_TITLE_CHARS } from '../src/model.ts';

const entry = (id, text) => ({ type: 'message', id, parentId: null, timestamp: '2026-11-06T13:00:00Z', message: { role: 'user', content: text, timestamp: 1 } });
const evidence = (id, text) => evidenceFromEntry('native', 'root', entry(id, text));
const proposal = (ref) => ({ episodeId: null, expectedRevision: 0, title: 'Reproduce failure', kind: 'experiment', status: 'failed', claims: [{ section: 'objective', basis: 'reported', text: 'Reproduce the failure', evidence: [ref] }] });
function fixture(t, memory) {
  const dir = mkdtempSync(join(tmpdir(), 'historian-test-'));
  const path = memory ? ':memory:' : join(dir, 'journal.sqlite');
  const store = new JournalStore(path, '/repo/.git');
  t.after(() => { store.close(); rmSync(dir, { recursive: true, force: true }); });
  return { store, dir, path };
}

for (const memory of [true, false]) {
  test(`journal contract (${memory ? 'memory SQLite' : 'filesystem SQLite'}): atomic progress and idempotent commit`, t => {
    const { store } = fixture(t, memory); const e = evidence('e1', 'Reproduce the failure');
    store.capture('root', true, [{ sourceId: 'main', offset: 1 }], [e], []);
    const batch = store.batch('root', MAX_BATCH_EVENTS); assert.equal(batch.evidence.length, 1);
    const p = proposal(e.ref);
    const result = store.commit(batch, [p], { provider: 'fixture', model: 'scripted', thinking: 'off', objective: 'v1', usage: null });
    assert.equal(result.length, 1); assert.equal(store.batch('root', MAX_BATCH_EVENTS), null);
    assert.deepEqual(store.commit(batch, [p], { provider: 'fixture', model: 'scripted', thinking: 'off', objective: 'v1', usage: null }), result);
    assert.equal(store.recent(10).length, 1);
    assert.deepEqual(store.state('root').cursors, [{ sourceId: 'main', offset: 1 }]);
  });
  test(`journal contract (${memory}): OFF fences publication, preserves pending evidence`, t => {
    const { store } = fixture(t, memory); const e = evidence('e1', 'Attempt');
    store.capture('root', true, [], [e], []); const batch = store.batch('root', MAX_BATCH_EVENTS);
    store.capture('root', false, [], [], ['disabled interval']);
    assert.throws(() => store.commit(batch, [proposal(e.ref)], { provider: 'f', model: 'm', thinking: 'off', objective: 'v1', usage: null }), /disabled|epoch/);
    store.capture('root', true, [], [], []); assert.equal(store.batch('root', MAX_BATCH_EVENTS).evidence.length, 1);
  });
  test(`journal contract (${memory}): empty batch result is a committed receipt`, t => {
    const { store } = fixture(t, memory); store.capture('root', true, [], [evidence('e1', 'ls')], []);
    store.commit(store.batch('root', MAX_BATCH_EVENTS), [], { provider: 'f', model: 'm', thinking: 'off', objective: 'v1', usage: null });
    assert.equal(store.batch('root', MAX_BATCH_EVENTS), null); assert.deepEqual(store.recent(10), []);
  });
  test(`journal contract (${memory}): changed evidence and foreign references rejected`, t => {
    const { store } = fixture(t, memory); const e = evidence('e1', 'First');
    store.capture('root', true, [], [e], []);
    assert.throws(() => store.capture('root', true, [], [evidence('e1', 'Changed')], []), /integrity/);
    assert.throws(() => store.commit(store.batch('root', MAX_BATCH_EVENTS), [proposal('foreign')], { provider: 'f', model: 'm', thinking: 'off', objective: 'v1', usage: null }), /evidence/);
    assert.equal(store.batch('root', MAX_BATCH_EVENTS).evidence.length, 1);
  });
}

test('refusing an unrelated database does not switch its journal mode', t => {
  const dir = mkdtempSync(join(tmpdir(), 'historian-foreign-'));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  const path = join(dir, 'journal.sqlite');
  const foreign = new DatabaseSync(path);
  foreign.exec('CREATE TABLE other(value TEXT)');
  const mode = foreign.prepare('PRAGMA journal_mode').get().journal_mode;
  foreign.close();
  assert.throws(() => new JournalStore(path, 'project'), /Unversioned/);
  const check = new DatabaseSync(path, { readOnly: true });
  try { assert.equal(check.prepare('PRAGMA journal_mode').get().journal_mode, mode); }
  finally { check.close(); }
});

test('shared project: concurrent sessions append and stale episode updates cannot overwrite', t => {
  const { store, path } = fixture(t, false); const second = new JournalStore(path, '/repo/.git'); t.after(() => second.close());
  const e1 = evidence('e1', 'First'); const e2 = evidence('e2', 'Second');
  store.capture('one', true, [], [e1], []); second.capture('two', true, [], [e2], []);
  const meta = { provider: 'f', model: 'm', thinking: 'off', objective: 'v1', usage: null };
  const [first] = store.commit(store.batch('one', MAX_BATCH_EVENTS), [proposal(e1.ref)], meta);
  const update = { ...proposal(e2.ref), episodeId: first.episodeId, expectedRevision: 1 };
  second.commit(second.batch('two', MAX_BATCH_EVENTS), [update], meta);
  store.capture('one', true, [], [evidence('e3', 'Third')], []);
  assert.throws(() => store.commit(store.batch('one', MAX_BATCH_EVENTS), [{ ...proposal(evidence('e3', 'Third').ref), episodeId: first.episodeId, expectedRevision: 1 }], meta), /revision/);
  assert.equal(store.recent(10)[0].revision, 2);
  assert.equal(statSync(path).mode & 0o777, 0o600);
});

test('capture coverage gaps accompany worker batches and the published journal even with no episodes', t => {
  const { store } = fixture(t, true); const e = evidence('e1', 'ls');
  store.capture('root', true, [], [e], ['Unobserved offline interval omitted']);
  const batch = store.batch('root', MAX_BATCH_EVENTS); assert.deepEqual(batch.gaps, ['Unobserved offline interval omitted']);
  store.commit(batch, [], { provider: 'f', model: 'm', thinking: 'off', objective: 'v1', usage: null });
  assert.match(store.render(), /Unobserved offline interval omitted/);
});

test('processed mechanical bodies are not retained in evidence or duplicated in receipts', t => {
  const { store, path } = fixture(t, false);
  const selected = evidence('selected', 'SELECTED_PROCEDURE'); const omitted = evidence('omitted', 'UNSELECTED_MECHANICAL_STDOUT');
  store.capture('root', true, [], [selected, omitted], []);
  store.commit(store.batch('root', MAX_BATCH_EVENTS), [proposal(selected.ref)], { provider: 'f', model: 'm', thinking: 'off', objective: 'v1', usage: null });
  const db = new DatabaseSync(path, { readOnly: true });
  try {
    assert.equal(db.prepare('SELECT body FROM evidence WHERE ref=?').get(omitted.ref).body, null);
    assert.match(db.prepare('SELECT body FROM evidence WHERE ref=?').get(selected.ref).body, /SELECTED_PROCEDURE/);
    assert.doesNotMatch(db.prepare('SELECT body FROM commits').get().body, /SELECTED_PROCEDURE|UNSELECTED_MECHANICAL_STDOUT/);
  } finally { db.close(); }
  store.capture('root', true, [], [omitted], []); assert.equal(store.batch('root', MAX_BATCH_EVENTS), null, 'digest identity still deduplicates pruned entries');
  assert.throws(() => store.capture('root', true, [], [evidence('omitted', 'changed')], []), /integrity/);
  assert.match(store.render(), /Reproduce the failure/);
});

test('extraction excludes hidden reasoning/system/self activity and redacts before inference', () => {
  const e = entry('e', 'Authorization: Bearer abc-secret-token');
  assert.doesNotMatch(evidenceFromEntry('s', 'root', e).text, /abc-secret-token/);
  assert.equal(evidenceFromEntry('s', 'root', { ...e, message: { role: 'system', content: 'SECRET_SYSTEM' } }), null);
  assert.equal(evidenceFromEntry('s', 'root', { ...e, type: 'custom', customType: 'historian.state', data: {} }), null);
  const a = { ...e, message: { role: 'assistant', content: [{ type: 'thinking', thinking: 'PRIVATE_REASONING' }, { type: 'text', text: 'Visible observation' }] } };
  assert.doesNotMatch(evidenceFromEntry('s', 'root', a).text, /PRIVATE_REASONING/);
});

test('redaction covers quoted credentials and structured tool arguments before serialization', () => {
  for (const secret of ['password="SENTINEL_SECRET"', "password='SENTINEL SECRET'", 'TOKEN="SENTINEL_SECRET"']) {
    assert.doesNotMatch(evidenceFromEntry('s', 'root', entry('e', secret)).text, /SENTINEL|SECRET/);
  }
  const e = entry('e', 'unused');
  e.message = { role: 'assistant', content: [{ type: 'toolCall', id: 'c', name: 'api', arguments: { password: 'SENTINEL SECRET', nested: { api_key: 'SENTINEL_KEY' } } }] };
  assert.doesNotMatch(evidenceFromEntry('s', 'root', e).text, /SENTINEL|SECRET/);
});

test('serialized evidence respects batch bounds even with quote-heavy content', t => {
  const { store } = fixture(t, true); const e = evidence('quotes', '"'.repeat(50000));
  store.capture('root', true, [], [e], []);
  assert.ok(store.batch('root', MAX_BATCH_EVENTS).evidence.reduce((n, item) => n + JSON.stringify(item).length, 0) <= MAX_BATCH_CHARS);
});

test('proposal validation rejects unsupported shapes and evidence-free claims', () => {
  assert.deepEqual(validateProposals([], new Set()), []);
  assert.throws(() => validateProposals([{ ...proposal('e'), status: 'probably' }], new Set(['e'])), /status/);
  assert.throws(() => validateProposals([{ ...proposal('e'), claims: [{ section: 'outcome', basis: 'observed', text: 'All done', evidence: [] }] }], new Set()), /evidence/);
});

test('the journal accepts at a commit only whole proposals within its bounds, whoever made them', () => {
  const allowed = new Set(['e']); const valid = proposal('e'); const claim = valid.claims[0];
  const update = { ...valid, episodeId: 'episode', expectedRevision: 3 };
  assert.deepEqual(validateProposals([valid, update], allowed), [valid, update]);
  assert.deepEqual(validateProposals([{ ...valid, claims: [{ ...claim, evidence: ['e', 'e'] }] }], allowed)[0].claims[0].evidence, ['e']);
  assert.equal(validateProposals(Array.from({ length: MAX_PROPOSALS }, () => valid), allowed).length, MAX_PROPOSALS);
  const bounded = { ...valid, title: 't'.repeat(MAX_TITLE_CHARS), claims: Array.from({ length: MAX_CLAIMS_PER_PROPOSAL }, () => ({ ...claim, text: 'c'.repeat(MAX_CLAIM_CHARS) })) };
  assert.deepEqual(validateProposals([bounded], allowed), [bounded]);
  for (const [refused, why] of [
    [{ proposals: [valid] }, /proposals array/], [Array.from({ length: MAX_PROPOSALS + 1 }, () => valid), /proposals array/],
    [[{ ...valid, extra: true }], /fields/], [[{ ...valid, claims: [{ ...claim, extra: true }] }], /fields/], [[(({ status: _omitted, ...rest }) => rest)(valid)], /fields/],
    [[{ ...valid, expectedRevision: 1 }], /revision/], [[{ ...update, expectedRevision: -1 }], /revision/], [[{ ...update, expectedRevision: 1.5 }], /revision/], [[{ ...update, expectedRevision: '3' }], /revision/],
    [[update, { ...update, title: 'Again' }], /Duplicate episode/], [[{ ...update, episodeId: '' }], /episode ID/], [[{ ...update, episodeId: 'e'.repeat(MAX_EPISODE_ID_CHARS + 1) }], /episode ID/],
    [[{ ...valid, title: ' ' }], /title/], [[{ ...valid, title: 't'.repeat(MAX_TITLE_CHARS + 1) }], /title/], [[{ ...valid, title: 'a\0b' }], /title/],
    [[{ ...valid, kind: 'research' }], /kind/], [[{ ...valid, claims: [] }], /claims/], [[{ ...valid, claims: Array.from({ length: MAX_CLAIMS_PER_PROPOSAL + 1 }, () => claim) }], /claims/],
    [[{ ...valid, claims: [{ ...claim, section: 'hypothesis' }] }], /section/], [[{ ...valid, claims: [{ ...claim, basis: 'assumed' }] }], /basis/],
    [[{ ...valid, claims: [{ ...claim, text: 'c'.repeat(MAX_CLAIM_CHARS + 1) }] }], /claim/], [[{ ...valid, claims: [{ ...claim, text: '' }] }], /claim/],
    [[{ ...valid, claims: [{ ...claim, evidence: ['e', 'other'] }] }], /evidence/], [[{ ...valid, claims: [{ ...claim, evidence: 'e' }] }], /evidence/],
  ]) assert.throws(() => validateProposals(refused, allowed), why, JSON.stringify(refused).slice(0, 120));
});

test('a batch holds at most the given number of events, oldest first, and the limit is checked', t => {
  const { store } = fixture(t, true);
  const events = Array.from({ length: 5 }, (_, n) => evidence(`e${n}`, `Event ${n}`));
  store.capture('root', true, [], events, []);
  assert.deepEqual(store.batch('root', 2).evidence.map(e => e.ref), events.slice(0, 2).map(e => e.ref));
  assert.equal(store.batch('root', 1).evidence.length, 1);
  assert.equal(store.batch('root', MAX_BATCH_EVENTS).evidence.length, 5);
  assert.notEqual(store.batch('root', 2).id, store.batch('root', MAX_BATCH_EVENTS).id);
  for (const limit of [0, -1, 1.5, MAX_BATCH_EVENTS + 1, undefined]) assert.throws(() => store.batch('root', limit), /Invalid batch limit/);
});

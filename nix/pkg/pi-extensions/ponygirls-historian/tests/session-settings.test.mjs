import assert from 'node:assert/strict';
import test from 'node:test';
import { mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import { tmpdir } from 'node:os';
import { SessionManager } from '@earendil-works/pi-coding-agent';
import { sessionEnabled, sessionSetting } from '@ponygirls/pi-settings';
import { DEFAULT_FOCUS, ENABLED_TYPE, FOCUS_TYPE, MODEL_TYPE, UPLOAD_TYPE, effectivePreferences,
  sessionFocus, sessionModel } from '../src/preferences.ts';
import { JournalEntries } from '../src/journal-entries.ts';
import { SessionSettingsReader } from '../src/session-settings.ts';
import { countedJournal } from './fixtures/counted-journal.mjs';

const a = { provider: 'fixture-a', id: 'a', thinking: 'off' };
const b = { provider: 'fixture-b', id: 'b', thinking: 'high' };
const TYPES = [ENABLED_TYPE, MODEL_TYPE, FOCUS_TYPE];
/** The record type with which earlier builds stored a session's approval of a model: no setting, whatever it holds. */
const LEGACY_CONSENT_TYPE = 'historian.consent';
const defaults = { enabled: false, enabledGeneration: 0, model: null, focus: DEFAULT_FOCUS };

/** The session's settings by a scan of the whole journal, in the order in which the configuration has always read them. */
function scanned(entries, sessionId) {
  const enabledRevision = effectivePreferences(defaults, entries, sessionId).enabledRevision;
  const revisions = new Map();
  entries.forEach((entry, index) => {
    if (entry.type !== 'custom' || !TYPES.includes(entry.customType)) return;
    const data = entry.data;
    if (typeof data === 'object' && data !== null && 'sessionId' in data && data.sessionId === sessionId) revisions.set(entry.customType, index + 1);
  });
  return {
    enabled: sessionEnabled(entries, sessionId, ENABLED_TYPE), enabledRevision,
    model: sessionSetting(entries, sessionId, MODEL_TYPE, sessionModel),
    focus: sessionSetting(entries, sessionId, FOCUS_TYPE, sessionFocus),
    upload: sessionEnabled(entries, sessionId, UPLOAD_TYPE),
    revisions: [...revisions].sort(([left], [right]) => left.localeCompare(right)),
  };
}
const outcome = read => { try { return { value: read() }; } catch (error) { return { error: String(error) }; } };

test('the incremental reader agrees with the scan of the whole journal after every step', () => {
  const j = countedJournal('root'); let reader = new SessionSettingsReader();
  const agree = step => assert.deepEqual(outcome(() => reader.read(j.source)), outcome(() => scanned(j.entries(), j.sessionId())), step);
  agree('empty journal');
  j.message('anchor'); agree('an entry of no setting');
  j.setting(ENABLED_TYPE, { enabled: true }); agree('enabled');
  j.setting(MODEL_TYPE, { model: a }); j.setting(FOCUS_TYPE, { focus: 'Experiments only' }); j.setting(LEGACY_CONSENT_TYPE, { model: a });
  agree('two records and a consent record of an earlier build appended between two reads');
  const settled = { enabled: true, enabledRevision: 2, model: a, focus: 'Experiments only', upload: null, revisions: [[ENABLED_TYPE, 2], [FOCUS_TYPE, 4], [MODEL_TYPE, 3]] };
  assert.deepEqual(reader.read(j.source), settled);
  j.setting(LEGACY_CONSENT_TYPE, { model: null }); j.setting(LEGACY_CONSENT_TYPE, {}); j.setting(LEGACY_CONSENT_TYPE, { model: 'no model' });
  j.record(LEGACY_CONSENT_TYPE, 'text'); j.record(LEGACY_CONSENT_TYPE, [{ sessionId: 'root' }]); j.record(LEGACY_CONSENT_TYPE, {});
  agree('consent records of an earlier build, malformed ones too');
  assert.deepEqual(reader.read(j.source), settled, 'they are no setting and no fault');
  j.record(MODEL_TYPE, { version: 1, sessionId: 'foreign', model: b }); agree('a record of another session is skipped and moves no revision');
  j.record('another.type', { version: 1, sessionId: 'root' }); agree('another type is skipped');
  j.setting(MODEL_TYPE, { model: null }); agree('an explicit null replaces the model and still moves its revision');
  j.setting(ENABLED_TYPE, { enabled: null }); agree('an explicit inherit keeps the position of its record');
  j.setting(FOCUS_TYPE, { focus: null }); agree('an explicit null focus');
  j.setting(UPLOAD_TYPE, { enabled: true }); agree('the upload switch');
  assert.deepEqual([reader.read(j.source).upload, reader.read(j.source).revisions.map(([customType]) => customType)], [true, [ENABLED_TYPE, FOCUS_TYPE, MODEL_TYPE]],
    'its record has no revision: its position is no part of what capture observes');
  j.record(UPLOAD_TYPE, { version: 1, sessionId: 'foreign', enabled: false }); agree('the upload record of another session is skipped');
  j.setting(UPLOAD_TYPE, { enabled: null }); agree('an explicit inherit of the upload switch');
  j.setting(UPLOAD_TYPE, { enabled: 'yes' }); agree('an invalid upload record is a fault');
  j.setting(UPLOAD_TYPE, { enabled: false }); agree('repaired by a later record of its type');

  j.record(MODEL_TYPE, { version: 2, sessionId: 'root', model: a });
  assert.throws(() => reader.read(j.source)); agree('the newest model record of this session has another version');
  j.message('later'); agree('the fault stays while nothing newer decides');
  j.setting(FOCUS_TYPE, { focus: 'After the fault' }); agree('a record of another type does not repair it');
  j.setting(MODEL_TYPE, { model: b }); agree('a later valid record of that type repairs');

  j.setting(FOCUS_TYPE, { focus: '' }); agree('an invalid focus');
  j.setting(MODEL_TYPE, {}); agree('two faults: the configuration reports the one it reads first');
  j.setting(ENABLED_TYPE, { enabled: 'yes' }); agree('three faults');
  j.setting(ENABLED_TYPE, { enabled: false }); agree('the first repaired, the next reported');
  j.setting(FOCUS_TYPE, { focus: 'Repaired' }); j.setting(MODEL_TYPE, { model: b }); agree('all repaired');

  j.record(ENABLED_TYPE, {}); agree('a record without a session id is a fault for every session');
  j.record(ENABLED_TYPE, { version: 1, sessionId: 'foreign', enabled: true }); agree('a foreign record after it does not repair');
  j.setting(ENABLED_TYPE, { enabled: true }); agree('a record of this session does');
  j.record(MODEL_TYPE, 'text'); agree('data that is no object');
  j.record(MODEL_TYPE, [{ sessionId: 'root' }]); agree('data that is an array');
  j.setting(MODEL_TYPE, { model: a }); agree('repaired again');

  reader = new SessionSettingsReader(); agree('a reader built anew over the same journal, as after a reload');
  j.setting(MODEL_TYPE, { model: a }); agree('and what is appended after it');

  const length = j.length();
  j.setting(ENABLED_TYPE, { enabled: false }); j.setting(MODEL_TYPE, { model: b }); agree('before the journal is cut');
  j.reload(length, entry => entry); agree('the session loaded again, shorter, is read from its start');
  j.reload(3, entry => entry); agree('and a much shorter one');
  j.setting(ENABLED_TYPE, { enabled: true }); j.setting(MODEL_TYPE, { model: a }); j.message('newest'); agree('before the same ids are loaded again');
  j.reload(j.length(), entry => entry.customType === ENABLED_TYPE ? { ...entry, data: { ...entry.data, enabled: false } } : entry);
  agree('loaded again with as many entries, the same ids and an earlier setting changed');
  j.replace('other'); agree('another session with an empty journal');
  j.record(ENABLED_TYPE, { version: 1, sessionId: 'root', enabled: true }); agree('the earlier session is foreign to it');
  j.setting(ENABLED_TYPE, { enabled: true }); j.setting(MODEL_TYPE, { model: b }); agree("the other session's own records");
});

test('the reader agrees with the scan after every step of a generated journal', () => {
  // A fixed multiplicative congruential sequence: the same journal on every run.
  let state = 20261204;
  const below = bound => { state = state * 48271 % 2147483647; return state % bound; };
  const payloads = {
    [ENABLED_TYPE]: { valid: [{ enabled: true }, { enabled: false }, { enabled: null }], invalid: [{ enabled: 'yes' }, {}] },
    [MODEL_TYPE]: { valid: [{ model: a }, { model: b }, { model: null }], invalid: [{ model: { provider: '', id: 'a', thinking: 'off' } }, {}] },
    [FOCUS_TYPE]: { valid: [{ focus: 'First' }, { focus: 'Second' }, { focus: null }], invalid: [{ focus: '' }, { focus: 7 }] },
    [LEGACY_CONSENT_TYPE]: { valid: [{ model: a }, { model: b }, { model: null }], invalid: [{ model: 'a' }, {}] },
    [UPLOAD_TYPE]: { valid: [{ enabled: true }, { enabled: false }, { enabled: null }], invalid: [{ enabled: 1 }, {}] },
  };
  const GENERATED = [...TYPES, LEGACY_CONSENT_TYPE, UPLOAD_TYPE];
  const j = countedJournal('root'); let reader = new SessionSettingsReader(), faults = 0, restarts = 0, values = 0;
  for (let step = 0; step < 4000; step++) {
    const customType = GENERATED[below(GENERATED.length)], kind = below(100);
    const payload = below(12) === 0 ? payloads[customType].invalid[below(2)] : payloads[customType].valid[below(3)];
    if (kind < 40) j.message(`step ${step}`);
    else if (kind < 80) j.setting(customType, payload);
    else if (kind < 86) j.record(customType, { version: 1, sessionId: 'foreign', ...payload });
    else if (kind < 87) j.record(customType, { version: 2, sessionId: j.sessionId(), ...payload });
    else if (kind < 88) j.record(customType, payload);
    else if (kind < 89) j.record(customType, below(2) === 0 ? null : 'text');
    else if (kind < 91) j.record('another.type', { version: 1, sessionId: j.sessionId(), ...payload });
    else if (kind < 93) { j.reload(below(j.length() + 1), entry => entry); restarts++; }
    else if (kind < 94) { j.reload(j.length(), entry => entry.customType === customType ? { ...entry, data: { version: 1, sessionId: j.sessionId(), ...payload } } : entry); restarts++; }
    else if (kind < 95) { j.replace(below(2) === 0 ? 'root' : 'other'); restarts++; }
    else if (kind < 97) { reader = new SessionSettingsReader(); restarts++; }
    else { j.message('left unread until the next step'); continue; }
    const read = outcome(() => reader.read(j.source));
    assert.deepEqual(read, outcome(() => scanned(j.entries(), j.sessionId())), `step ${step}`);
    if ('error' in read) faults++; else if (read.value.revisions.length > 0) values++;
  }
  assert.ok(faults > 1000 && restarts > 200 && values > 2000, `the generated journal reaches faults (${faults}), restarts (${restarts}) and values (${values})`);
});

test('the reader agrees with the scan over a real session manager through navigation and a fork', () => {
  const manager = SessionManager.inMemory(); let reader = new SessionSettingsReader();
  const agree = step => assert.deepEqual(outcome(() => reader.read(manager)), outcome(() => scanned(manager.getEntries(), manager.getSessionId())), step);
  const set = (customType, data) => manager.appendCustomEntry(customType, { version: 1, sessionId: manager.getSessionId(), ...data });
  agree('empty journal');
  const root = manager.appendMessage({ role: 'user', content: 'anchor', timestamp: 1 }); agree('a message');
  const on = set(ENABLED_TYPE, { enabled: true }); set(MODEL_TYPE, { model: a }); agree('enabled with a model');
  manager.branch(root); agree('navigation keeps the settings of the whole session');
  set(FOCUS_TYPE, { focus: 'On another branch' }); set(LEGACY_CONSENT_TYPE, { model: a }); agree('records on another branch');
  manager.branch(on); set(ENABLED_TYPE, { enabled: null }); agree('and back');
  assert.equal(reader.read(manager).revisions.length, 3);
  manager.createBranchedSession(manager.getLeafId()); agree("a fork does not inherit the parent's settings");
  assert.deepEqual(reader.read(manager).revisions, []);
  set(MODEL_TYPE, { model: b }); agree("the fork's own record");
  reader = new SessionSettingsReader(); agree('a reader built anew');
});

// Regression: the reader took an unchanged leaf for an unchanged journal. With the Historian switched off by a
// record that tree navigation then left behind, it went on resolving the session as enabled.
test('a setting appended and then left behind by navigation back to the leaf of the previous read counts at the next read', () => {
  const manager = SessionManager.inMemory(), reader = new SessionSettingsReader();
  const anchor = manager.appendCustomEntry('fixture.anchor', {});
  assert.deepEqual(reader.read(manager).revisions, []);
  manager.appendCustomEntry(ENABLED_TYPE, { version: 1, sessionId: manager.getSessionId(), enabled: false });
  manager.branch(anchor);
  assert.equal(manager.getLeafId(), anchor);
  assert.deepEqual(outcome(() => reader.read(manager)), outcome(() => scanned(manager.getEntries(), manager.getSessionId())));
  assert.deepEqual([reader.read(manager).enabled, reader.read(manager).revisions], [false, [[ENABLED_TYPE, 2]]]);
});

// Regression: the same session and leaf ids were taken for the same journal.
test('a session file loaded again under the same session and leaf ids, with an earlier setting changed, is read from its start', t => {
  const dir = mkdtempSync(join(tmpdir(), 'historian-session-reload-'));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  const manager = SessionManager.inMemory(dir), reader = new SessionSettingsReader();
  const set = (customType, data) => manager.appendCustomEntry(customType, { version: 1, sessionId: manager.getSessionId(), ...data });
  manager.appendMessage({ role: 'user', content: 'anchor', timestamp: 1 });
  const enabled = set(ENABLED_TYPE, { enabled: true }); const leaf = set(MODEL_TYPE, { model: a });
  assert.deepEqual([reader.read(manager).enabled, reader.read(manager).revisions], [true, [[ENABLED_TYPE, 2], [MODEL_TYPE, 3]]]);
  const sessionId = manager.getSessionId(), path = join(dir, 'reloaded.jsonl');
  const lines = [manager.getHeader(), ...manager.getEntries()].map(entry => entry.id === enabled ? { ...entry, data: { ...entry.data, enabled: false } } : entry);
  writeFileSync(path, lines.map(line => JSON.stringify(line)).join('\n') + '\n');
  manager.setSessionFile(path);
  assert.deepEqual([manager.getSessionId(), manager.getLeafId(), manager.getEntries().length], [sessionId, leaf, 3]);
  assert.deepEqual(outcome(() => reader.read(manager)), outcome(() => scanned(manager.getEntries(), manager.getSessionId())));
  assert.deepEqual([reader.read(manager).enabled, reader.read(manager).revisions], [false, [[ENABLED_TYPE, 2], [MODEL_TYPE, 3]]]);
});

test('the kept journal holds the entries pi returns after every step, and is copied only after the journal changed', () => {
  const j = countedJournal('root'), kept = new JournalEntries();
  const agree = step => {
    const read = kept.read(j.source), held = j.presented();
    assert.ok(read.length === held.length && read.every((entry, index) => entry === held[index]), step);
  };
  agree('empty journal');
  j.message('one'); j.message('two'); agree('two entries appended between two reads');
  const copies = j.copies();
  for (let n = 0; n < 50; n++) agree('unchanged');
  assert.equal(j.copies(), copies);
  j.setting(ENABLED_TYPE, { enabled: true }); agree('one more');
  assert.equal(j.copies(), copies + 1);
  j.reload(1, entry => entry); agree('the session loaded again, shorter');
  j.message('after the cut'); j.message('and more'); agree('grown again past its earlier length');
  j.reload(j.length(), entry => entry); agree('loaded again with as many entries and the same ids: other entry objects');
  j.replace('other'); agree('another session');
  j.message('its first entry'); agree("the other session's entry");
});

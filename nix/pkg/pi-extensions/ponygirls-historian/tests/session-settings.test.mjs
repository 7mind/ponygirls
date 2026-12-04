import assert from 'node:assert/strict';
import test from 'node:test';
import { SessionManager } from '@earendil-works/pi-coding-agent';
import { sessionEnabled, sessionSetting } from '@ponygirls/pi-settings';
import { CONSENT_TYPE, DEFAULT_FOCUS, ENABLED_TYPE, FOCUS_TYPE, MODEL_TYPE, effectivePreferences,
  sessionConsent, sessionFocus, sessionModel } from '../src/preferences.ts';
import { JournalEntries } from '../src/journal-entries.ts';
import { SessionSettingsReader } from '../src/session-settings.ts';
import { countedJournal } from './fixtures/counted-journal.mjs';

const a = { provider: 'fixture-a', id: 'a', thinking: 'off' };
const b = { provider: 'fixture-b', id: 'b', thinking: 'high' };
const TYPES = [ENABLED_TYPE, MODEL_TYPE, FOCUS_TYPE, CONSENT_TYPE];
const defaults = { enabled: false, enabledGeneration: 0, model: null, approvedModel: null, focus: DEFAULT_FOCUS };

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
    consent: sessionSetting(entries, sessionId, CONSENT_TYPE, sessionConsent),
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
  j.setting(MODEL_TYPE, { model: a }); j.setting(FOCUS_TYPE, { focus: 'Experiments only' }); j.setting(CONSENT_TYPE, { model: a });
  agree('three records appended between two reads');
  assert.deepEqual(reader.read(j.source), { enabled: true, enabledRevision: 2, model: a, focus: 'Experiments only', consent: { model: a },
    revisions: [[CONSENT_TYPE, 5], [ENABLED_TYPE, 2], [FOCUS_TYPE, 4], [MODEL_TYPE, 3]] });
  j.record(MODEL_TYPE, { version: 1, sessionId: 'foreign', model: b }); agree('a record of another session is skipped and moves no revision');
  j.record('another.type', { version: 1, sessionId: 'root' }); agree('another type is skipped');
  j.setting(MODEL_TYPE, { model: null }); agree('an explicit null replaces the model and still moves its revision');
  j.setting(ENABLED_TYPE, { enabled: null }); agree('an explicit inherit keeps the position of its record');
  j.setting(CONSENT_TYPE, { model: null }); agree('a withdrawn consent is a value, not an absence');
  j.setting(FOCUS_TYPE, { focus: null }); agree('an explicit null focus');

  j.record(MODEL_TYPE, { version: 2, sessionId: 'root', model: a });
  assert.throws(() => reader.read(j.source)); agree('the newest model record of this session has another version');
  j.message('later'); agree('the fault stays while nothing newer decides');
  j.setting(FOCUS_TYPE, { focus: 'After the fault' }); agree('a record of another type does not repair it');
  j.setting(MODEL_TYPE, { model: b }); agree('a later valid record of that type repairs');

  j.setting(FOCUS_TYPE, { focus: '' }); agree('an invalid focus');
  j.setting(CONSENT_TYPE, {}); agree('two faults: the configuration reports the one it reads first');
  j.setting(ENABLED_TYPE, { enabled: 'yes' }); agree('three faults');
  j.setting(ENABLED_TYPE, { enabled: false }); agree('the first repaired, the next reported');
  j.setting(FOCUS_TYPE, { focus: 'Repaired' }); j.setting(CONSENT_TYPE, { model: b }); agree('all repaired');

  j.record(ENABLED_TYPE, {}); agree('a record without a session id is a fault for every session');
  j.record(ENABLED_TYPE, { version: 1, sessionId: 'foreign', enabled: true }); agree('a foreign record after it does not repair');
  j.setting(ENABLED_TYPE, { enabled: true }); agree('a record of this session does');
  j.record(CONSENT_TYPE, 'text'); agree('data that is no object');
  j.record(CONSENT_TYPE, [{ sessionId: 'root' }]); agree('data that is an array');
  j.setting(CONSENT_TYPE, { model: a }); agree('repaired again');

  reader = new SessionSettingsReader(); agree('a reader built anew over the same journal, as after a reload');
  j.setting(MODEL_TYPE, { model: a }); agree('and what is appended after it');

  const length = j.length();
  j.setting(ENABLED_TYPE, { enabled: false }); j.setting(MODEL_TYPE, { model: b }); agree('before the journal is cut');
  j.truncate(length); agree('a shorter journal is read again from its start');
  j.truncate(3); agree('and a much shorter one');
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
    [CONSENT_TYPE]: { valid: [{ model: a }, { model: b }, { model: null }], invalid: [{ model: 'a' }, {}] },
  };
  const j = countedJournal('root'); let reader = new SessionSettingsReader(), faults = 0, restarts = 0, values = 0;
  for (let step = 0; step < 4000; step++) {
    const customType = TYPES[below(TYPES.length)], kind = below(100);
    const payload = below(12) === 0 ? payloads[customType].invalid[below(2)] : payloads[customType].valid[below(3)];
    if (kind < 40) j.message(`step ${step}`);
    else if (kind < 80) j.setting(customType, payload);
    else if (kind < 86) j.record(customType, { version: 1, sessionId: 'foreign', ...payload });
    else if (kind < 87) j.record(customType, { version: 2, sessionId: j.sessionId(), ...payload });
    else if (kind < 88) j.record(customType, payload);
    else if (kind < 89) j.record(customType, below(2) === 0 ? null : 'text');
    else if (kind < 91) j.record('another.type', { version: 1, sessionId: j.sessionId(), ...payload });
    else if (kind < 94) { j.truncate(below(j.length() + 1)); restarts++; }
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
  set(FOCUS_TYPE, { focus: 'On another branch' }); set(CONSENT_TYPE, { model: a }); agree('records on another branch');
  manager.branch(on); set(ENABLED_TYPE, { enabled: null }); agree('and back');
  assert.equal(reader.read(manager).revisions.length, 4);
  manager.createBranchedSession(manager.getLeafId()); agree("a fork does not inherit the parent's settings");
  assert.deepEqual(reader.read(manager).revisions, []);
  set(MODEL_TYPE, { model: b }); agree("the fork's own record");
  reader = new SessionSettingsReader(); agree('a reader built anew');
});

test('the kept journal is what pi returns after every step, and is copied only after the leaf moved', () => {
  const j = countedJournal('root'), kept = new JournalEntries();
  const agree = step => assert.deepEqual(kept.read(j.source).map(entry => entry.id), j.entries().map(entry => entry.id), step);
  agree('empty journal');
  j.message('one'); j.message('two'); agree('two entries appended between two reads');
  const copies = j.copies();
  for (let n = 0; n < 50; n++) agree('unchanged');
  assert.equal(j.copies(), copies);
  j.setting(ENABLED_TYPE, { enabled: true }); agree('one more');
  assert.equal(j.copies(), copies + 1);
  j.truncate(1); agree('a shorter journal');
  j.message('after the cut'); j.message('and more'); agree('grown again past its earlier length');
  j.replace('other'); agree('another session');
  j.message('its first entry'); agree("the other session's entry");
});

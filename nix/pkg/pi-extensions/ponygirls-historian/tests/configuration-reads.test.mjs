import assert from 'node:assert/strict';
import test from 'node:test';
import { randomUUID } from 'node:crypto';
import { mkdtempSync, rmSync } from 'node:fs';
import { join } from 'node:path';
import { tmpdir } from 'node:os';
import { DEFAULT_FOCUS, FOCUS_TYPE, MODEL_TYPE, PreferenceStore } from '../src/preferences.ts';
import { ProjectSettings } from '../src/project-settings.ts';
import { ChroniclePreferences } from '../src/chronicle-preferences.ts';
import { countedJournal } from './fixtures/counted-journal.mjs';

const a = { provider: 'fixture-a', id: 'a', thinking: 'off' };
const b = { provider: 'fixture-b', id: 'b', thinking: 'high' };

test('a hundred reads of the configuration copy an unchanged journal once; a read after an append visits the new entry only', t => {
  const dir = mkdtempSync(join(tmpdir(), 'historian-session-settings-'));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  const preferences = new PreferenceStore(join(dir, 'historian.json'));
  preferences.write({ enabled: false, model: a, focus: DEFAULT_FOCUS });
  const j = countedJournal('root');
  for (let n = 0; n < 300; n++) j.message(`message ${n}`);
  j.setting(FOCUS_TYPE, { focus: 'Recorded early' });
  for (let n = 0; n < 300; n++) j.message(`message ${n}`);
  const ctx = { cwd: dir, isProjectTrusted: () => false, sessionManager: j.source };
  const settings = new ProjectSettings({ appendEntry: (customType, data) => { j.record(customType, data); } }, preferences, dir,
    candidate => candidate === ctx, { token: randomUUID }, new ChroniclePreferences(join(dir, 'historian-chronicle.json')));
  for (let n = 0; n < 100; n++) assert.equal(settings.read(ctx, null).focus, 'Recorded early');
  const hundredReads = j.copies();
  for (let n = 0; n < 10; n++) assert.deepEqual(settings.settingsSnapshot(ctx).session, { focus: 'Recorded early' });
  const withTenDialogReads = j.copies();

  j.forget();
  const appended = j.setting(MODEL_TYPE, { model: b });
  const config = settings.read(ctx, null);
  assert.deepEqual([config.model, config.modelSource, config.focus], [b, 'session', 'Recorded early']);
  assert.deepEqual({ hundredReads, withTenDialogReads, visitedAfterAnAppend: j.visited(), copiesAfterAnAppend: j.copies() },
    { hundredReads: 1, withTenDialogReads: 1, visitedAfterAnAppend: [appended], copiesAfterAnAppend: 2 });
});

import assert from 'node:assert/strict';
import test from 'node:test';
import { randomUUID } from 'node:crypto';
import {
  mkdirSync,
  mkdtempSync,
  readFileSync,
  rmSync,
  writeFileSync,
} from 'node:fs';
import { dirname, join } from 'node:path';
import { tmpdir } from 'node:os';
import {
  DEFAULT_FOCUS,
  PreferenceStore,
} from '../src/preferences.ts';
import {
  changedProject,
  readProject,
} from '../src/project-config.ts';
import {
  ProjectSettings,
} from '../src/project-settings.ts';
import { ChroniclePreferences } from '../src/chronicle-preferences.ts';

const a = { provider: 'fixture-a', id: 'a', thinking: 'off' };
const b = { provider: 'fixture-b', id: 'b', thinking: 'high' };
const clock = { token: randomUUID };
const setEnabled = value => ({
  key: 'enabled',
  op: 'set',
  value,
});

function writeDocument(snapshot) {
  assert.notEqual(snapshot.document, null);
  mkdirSync(dirname(snapshot.target), { recursive: true });
  writeFileSync(
    snapshot.target,
    JSON.stringify(snapshot.document),
  );
}

function fixture(t) {
  const directory = mkdtempSync(
    join(tmpdir(), 'historian-live-project-authority-'),
  );
  t.after(() => rmSync(directory, {
    recursive: true,
    force: true,
  }));

  const entries = [];
  const header = {};
  let trusted = true;
  const pi = {
    appendEntry(customType, data) {
      entries.push({
        type: 'custom',
        id: `entry-${entries.length}`,
        parentId: null,
        timestamp: '2026-11-13T00:00:00Z',
        customType,
        data,
      });
    },
  };

  function runtime(name) {
    let current = true;
    const preferences = new PreferenceStore(
      join(directory, name, 'historian.json'),
    );
    preferences.write({
      enabled: false,
      model: a,
      focus: DEFAULT_FOCUS,
    });
    const chronicle = new ChroniclePreferences(
      join(directory, name, 'historian-chronicle.json'),
    );
    const ctx = {
      cwd: directory,
      isProjectTrusted: () => trusted,
      sessionManager: {
        getSessionId: () => 'same-root',
        getHeader: () => header,
        getEntryCount: () => entries.length,
        getEntries: () => entries,
      },
    };
    const owner = new ProjectSettings(
      pi,
      preferences,
      directory,
      candidate => current && candidate === ctx,
      clock,
      chronicle,
    );
    return { preferences, chronicle, ctx, owner, setCurrent: value => { current = value; } };
  }

  return {
    directory,
    entries,
    pi,
    runtime,
    setTrusted: value => { trusted = value; },
  };
}

const enabledState = config => [config.enabled, config.enabledSource];

test('project ON in a trusted project file is effective as it is read; the file of an untrusted project does not count', t => {
  const f = fixture(t);
  const r = f.runtime('agent-a');
  const signal = new AbortController().signal;
  writeDocument(changedProject(
    readProject(r.ctx, f.directory),
    [setEnabled(true)],
    clock,
  ));

  const config = r.owner.read(r.ctx, null);
  assert.deepEqual(enabledState(config), [true, 'project']);
  assert.deepEqual(config.model, a);

  f.setTrusted(false);
  const untrusted = r.owner.read(r.ctx, null);
  assert.deepEqual(enabledState(untrusted), [false, 'global']);
  assert.equal(untrusted.projectSnapshot.document, null);
  assert.throws(
    () => r.owner.apply(r.ctx, [setEnabled(false)], signal),
    /require a trusted project/,
  );

  f.setTrusted(true);
  const regained = r.owner.read(r.ctx, null);
  assert.deepEqual(enabledState(regained), [true, 'project']);
  assert.equal(regained.boundaryKey, config.boundaryKey);
  assert.notEqual(untrusted.boundaryKey, config.boundaryKey);
  assert.equal(f.entries.length, 0);
});

test('a stale owner can neither read nor apply', t => {
  const f = fixture(t); const r = f.runtime('agent-a'); const signal = new AbortController().signal;
  assert.deepEqual(r.owner.apply(r.ctx, [setEnabled(true)], signal), { status: 'applied' });
  const target = r.owner.settingsSnapshot(r.ctx).targets.session;
  r.setCurrent(false);
  assert.throws(() => r.owner.read(r.ctx, null), /stale/);
  assert.throws(() => r.owner.apply(r.ctx, [setEnabled(false)], signal), /stale/);
  assert.throws(() => r.owner.applyScoped(r.ctx, 'session', [setEnabled(false)], signal, target), /stale/);
  r.setCurrent(true);
  assert.deepEqual(enabledState(r.owner.read(r.ctx, null)), [true, 'project']);
  assert.equal(f.entries.length, 0);
});

test('a new runtime reads the applied project ON as it is; a disposed owner reads nothing', t => {
  const f = fixture(t);
  const r = f.runtime('agent-a');

  assert.deepEqual(
    r.owner.apply(r.ctx, [setEnabled(true)], new AbortController().signal),
    { status: 'applied' },
  );
  assert.deepEqual(
    r.owner.apply(r.ctx, [setEnabled(true)], new AbortController().signal),
    { status: 'unchanged' },
  );
  r.owner.dispose();
  assert.throws(() => r.owner.read(r.ctx, null), /stale/);

  const replacement = new ProjectSettings(
    f.pi,
    r.preferences,
    f.directory,
    candidate => candidate === r.ctx,
    clock,
    r.chronicle,
  );
  assert.deepEqual(enabledState(replacement.read(r.ctx, null)), [true, 'project']);
  assert.equal(f.entries.length, 0);
});

test('a project file that cannot be read fails the read; restored, the project ON is read again', t => {
  const f = fixture(t);
  const r = f.runtime('agent-a');

  r.owner.apply(r.ctx, [setEnabled(true)], new AbortController().signal);
  const project = readProject(r.ctx, f.directory);
  const bytes = readFileSync(project.target, 'utf8');

  writeFileSync(project.target, '{');
  assert.throws(
    () => r.owner.read(r.ctx, null),
    /Cannot read valid/,
  );

  writeFileSync(project.target, bytes);
  assert.deepEqual(enabledState(r.owner.read(r.ctx, null)), [true, 'project']);
});

test('the boundary key follows the configuration alone: a changed project setting changes it, the old bytes restore it', t => {
  const f = fixture(t);
  const r = f.runtime('agent-a');
  const signal = new AbortController().signal;

  r.owner.apply(r.ctx, [setEnabled(true)], signal);
  const on = r.owner.read(r.ctx, null);
  const project = readProject(r.ctx, f.directory);
  const oldBytes = readFileSync(project.target, 'utf8');

  assert.deepEqual(
    r.owner.apply(r.ctx, [{ key: 'focus', op: 'set', value: 'Changed focus' }], signal),
    { status: 'applied' },
  );
  const changed = r.owner.read(r.ctx, null);
  assert.equal(changed.focus, 'Changed focus');
  assert.notEqual(changed.boundaryKey, on.boundaryKey);

  writeFileSync(project.target, oldBytes);
  assert.equal(r.owner.read(r.ctx, null).boundaryKey, on.boundaryKey);
  assert.equal(f.entries.length, 0);
});

test('cancellation in a token callback prevents the project write', t => {
  const f = fixture(t); const r = f.runtime('agent-a'); const abort = new AbortController();
  const owner = new ProjectSettings(f.pi, r.preferences, f.directory, candidate => candidate === r.ctx, {
    token() { abort.abort(); return randomUUID(); },
  }, r.chronicle);
  assert.throws(() => owner.apply(r.ctx, [setEnabled(true)], abort.signal), /cancelled/);
  assert.equal(readProject(r.ctx, f.directory).document, null);
  assert.equal(f.entries.length, 0);
  assert.deepEqual(enabledState(owner.read(r.ctx, null)), [false, 'global']);
});

for (const change of ['trust', 'cwd']) test(`token callback ${change} drift cannot mutate the prepared project target`, t => {
  const f = fixture(t); const r = f.runtime('agent-a'); const target = readProject(r.ctx, f.directory).target;
  const other = join(f.directory, 'other'); mkdirSync(other); let armed = true;
  const owner = new ProjectSettings(f.pi, r.preferences, f.directory, candidate => candidate === r.ctx, {
    token() {
      if (armed) { armed = false; if (change === 'trust') f.setTrusted(false); else r.ctx.cwd = other; }
      return randomUUID();
    },
  }, r.chronicle);
  assert.throws(() => owner.apply(r.ctx, [setEnabled(true)], new AbortController().signal), /changed|trust/);
  assert.equal(armed, false);
  assert.throws(() => readFileSync(target), { code: 'ENOENT' }); assert.equal(f.entries.length, 0);
});

test('different agentDirs contend on the same project-target lock', t => {
  const f = fixture(t);
  const first = f.runtime('agent-a');
  const second = f.runtime('agent-b');
  const signal = new AbortController().signal;

  assert.notEqual(
    first.preferences.path,
    second.preferences.path,
  );

  first.owner.apply(
    first.ctx,
    [setEnabled(true)],
    signal,
  );

  first.owner.withSnapshot(first.ctx, () => {
    assert.throws(
      () => second.owner.apply(
        second.ctx,
        [setEnabled(false)],
        signal,
      ),
      /Historian project settings lock timed out after 5000ms/,
    );
  });

  assert.equal(
    readProject(first.ctx, f.directory).document.enabled,
    true,
  );

  second.owner.apply(
    second.ctx,
    [setEnabled(false)],
    signal,
  );

  assert.equal(
    first.owner.read(first.ctx, null).enabled,
    false,
  );
});

test('mixed session ON applies the staged model, focus and enablement as they were asked, in that order', t => {
  const f = fixture(t); const r = f.runtime('agent-a'); const snapshot = r.owner.settingsSnapshot(r.ctx);
  r.owner.applyScoped(r.ctx, 'session', [setEnabled(true), { key: 'model', op: 'set', value: b }, { key: 'focus', op: 'set', value: 'Staged focus' }],
    new AbortController().signal, snapshot.targets.session);
  const config = r.owner.read(r.ctx, null);
  assert.deepEqual(config.model, b); assert.equal(config.focus, 'Staged focus');
  assert.deepEqual(enabledState(config), [true, 'session']);
  assert.deepEqual(f.entries.map(entry => [entry.customType, entry.data]), [
    ['historian.model', { version: 1, sessionId: 'same-root', model: b }],
    ['historian.focus', { version: 1, sessionId: 'same-root', focus: 'Staged focus' }],
    ['historian.enabled', { version: 1, sessionId: 'same-root', enabled: true }],
  ]);
});

test('mixed global inheritance enables with the managed model without materializing it', t => {
  const f = fixture(t); const r = f.runtime('agent-a');
  writeFileSync(join(dirname(r.preferences.path), 'historian-defaults.json'), JSON.stringify({ version: 1, journalRoot: null, model: b }));
  const snapshot = r.owner.settingsSnapshot(r.ctx);
  r.owner.applyScoped(r.ctx, 'global', [{ key: 'model', op: 'inherit' }, { key: 'focus', op: 'inherit' }, setEnabled(true)],
    new AbortController().signal, snapshot.targets.global);
  assert.deepEqual(r.preferences.readOverrides(), { enabled: true }); const defaults = r.preferences.read();
  assert.deepEqual(defaults.model, b); assert.equal(defaults.focus, DEFAULT_FOCUS);
  assert.deepEqual(enabledState(r.owner.read(r.ctx, null)), [true, 'global']);
  assert.equal(f.entries.length, 0);
});

for (const scope of ['global', 'session', 'project']) test(`${scope} ON without a configured model is refused and writes nothing`, t => {
  const f = fixture(t); const r = f.runtime('agent-a');
  r.preferences.update(() => ({ model: null }));
  const original = readFileSync(r.preferences.path, 'utf8'); const snapshot = r.owner.settingsSnapshot(r.ctx);
  assert.throws(() => r.owner.applyScoped(r.ctx, scope, [{ key: 'focus', op: 'set', value: 'Not written' }, setEnabled(true)],
    new AbortController().signal, snapshot.targets[scope]),
  scope === 'project' ? /^Error: Configure a Historian model before requesting project ON$/ : /^Error: Configure a Historian model before enabling$/);
  assert.equal(readFileSync(r.preferences.path, 'utf8'), original);
  assert.equal(readProject(r.ctx, f.directory).document, null);
  assert.equal(f.entries.length, 0);
});

for (const interruption of ['cancellation', 'a retired owner']) test(`${interruption} after historian.model prevents later native writes of a session apply`, t => {
  const f = fixture(t); const r = f.runtime('agent-a'); const abort = new AbortController(); const append = f.pi.appendEntry;
  t.mock.method(f.pi, 'appendEntry', (type, data) => {
    append(type, data);
    if (type !== 'historian.model') return;
    if (interruption === 'cancellation') abort.abort(); else r.setCurrent(false);
  });
  const snapshot = r.owner.settingsSnapshot(r.ctx);
  assert.throws(() => r.owner.applyScoped(r.ctx, 'session', [{ key: 'model', op: 'set', value: b }, setEnabled(true)],
    abort.signal, snapshot.targets.session), interruption === 'cancellation' ? /cancelled/ : /stale/);
  assert.deepEqual(f.entries.map(entry => entry.customType), ['historian.model']);
});

test('set-null model is rejected rather than silently interpreted as inheritance', t => {
  const f = fixture(t); const r = f.runtime('agent-a'); const original = readFileSync(r.preferences.path, 'utf8'); const snapshot = r.owner.settingsSnapshot(r.ctx);
  assert.throws(() => r.owner.applyScoped(r.ctx, 'global', [{ key: 'model', op: 'set', value: null }], new AbortController().signal,
    snapshot.targets.global), /use inherit/);
  assert.equal(readFileSync(r.preferences.path, 'utf8'), original);
});

test('an apply is pinned to the target it was opened for', t => {
  const f = fixture(t); const r = f.runtime('agent-a'); const signal = new AbortController().signal;
  const original = readFileSync(r.preferences.path, 'utf8');
  for (const scope of ['global', 'session', 'project']) {
    assert.throws(() => r.owner.applyScoped(r.ctx, scope, [setEnabled(true)], signal, 'another target'), new RegExp(`Historian ${scope} settings target changed`));
  }
  const target = r.owner.settingsSnapshot(r.ctx).targets.project;
  f.setTrusted(false);
  assert.throws(() => r.owner.applyScoped(r.ctx, 'project', [setEnabled(true)], signal, target), /Historian project settings require trust/);
  assert.equal(readFileSync(r.preferences.path, 'utf8'), original);
  assert.equal(f.entries.length, 0);
});

test('unknown trust is an error, not untrusted fallback', t => {
  const f = fixture(t);
  const r = f.runtime('agent-a');
  f.setTrusted(undefined);
  assert.throws(
    () => r.owner.read(r.ctx, null),
    /trust is unknown/,
  );
});

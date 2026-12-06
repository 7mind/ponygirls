import assert from 'node:assert/strict';
import test from 'node:test';
import { ScopedSettingsController, scopedBooleanField, applyScopedSettingsChanges, resolveScopedSetting, type ScopedSettingFields, type ScopedSettingsSnapshot, type ScopedSettingsScope, type ScopedSettingChange, type ScopedSettingEditResult } from '../src/scoped-settings.ts';

type Values = { enabled: boolean; model: string | null; pair: { low: number; high: number } };
function fixture() {
  let snapshot: ScopedSettingsSnapshot<Values> = {
    defaults: { enabled: false, model: null, pair: { low: 0.5, high: 0.7 } }, managed: { model: 'managed' }, global: {}, project: {}, session: {},
    projectTrusted: true, targets: { global: '/global', project: '/project', session: 'session-one' },
  };
  let writes = 0; let failWrite = false;
  let edit: (signal: AbortSignal) => Promise<ScopedSettingEditResult<string | null>> = async () => ({ kind: 'cancel' });
  const fields: ScopedSettingFields<Values> = {
    enabled: scopedBooleanField('Enabled', 'Operational preference, not approval.'),
    model: { kind: 'value', label: 'Model', description: 'Nullable value distinct from inheritance.',
      decode(value) { if (value !== null && typeof value !== 'string') throw new Error('Invalid model'); return value; },
      equals: (a, b) => a === b, format: value => value === null ? 'unconfigured' : value,
    edit: request => edit(request.signal) },
    pair: { kind: 'value', label: 'Pair', description: 'Atomic pair.',
      decode(value) {
        if (typeof value !== 'object' || value === null || !('low' in value) || !('high' in value) || typeof value.low !== 'number' || typeof value.high !== 'number' || value.low >= value.high) throw new Error('Invalid pair');
        return { low: value.low, high: value.high };
      }, equals: (a, b) => a.low === b.low && a.high === b.high, format: value => `${value.low}/${value.high}`,
    edit: async () => ({ kind: 'cancel' }) },
  };
  const order = ['enabled', 'model', 'pair'] as const;
  const apply = (scope: ScopedSettingsScope, changes: readonly ScopedSettingChange<Values>[], signal: AbortSignal): void => {
    signal.throwIfAborted(); if (failWrite) throw new Error('write failed'); writes++;
    snapshot = { ...snapshot, [scope]: applyScopedSettingsChanges(fields, order, snapshot[scope], changes) };
  };
  const controller = new ScopedSettingsController<Values>({ fields, order, inactive: (_key, values) => values.enabled ? '' : 'master off', adapter: { read: () => snapshot, apply, applied() {} } });
  return { controller, fields, order, read: () => snapshot, set: (value: ScopedSettingsSnapshot<Values>) => { snapshot = value; }, writes: () => writes,
    failWrite: () => { failWrite = true; }, editor: (value: typeof edit) => { edit = value; } };
}
async function apply(f: ReturnType<typeof fixture>) { const action = f.controller.beginApply(); assert.ok(action); await action.run(new AbortController().signal); }

test('per-field origins include managed and through-scope ignores stronger overrides', () => {
  const f = fixture(); f.set({ ...f.read(), global: { enabled: true }, project: { model: 'project' }, session: { enabled: false } });
  assert.deepEqual(resolveScopedSetting(f.read(), 'enabled', 'effective'), { value: false, origin: 'session' });
  assert.deepEqual(resolveScopedSetting(f.read(), 'enabled', 'global'), { value: true, origin: 'global' });
  assert.deepEqual(resolveScopedSetting(f.read(), 'model', 'global'), { value: 'managed', origin: 'managed' });
  assert.deepEqual(resolveScopedSetting({ ...f.read(), projectTrusted: false }, 'model', 'effective'), { value: 'managed', origin: 'managed' });
});

test('staged scopes remain independent; apply saves one scope and preserves unrelated fresh data', async () => {
  const f = fixture(); const c = f.controller;
  c.selectScope('global'); c.toggleSelected(); c.selectScope('project'); c.toggleSelected();
  assert.equal(f.writes(), 0); assert.equal(c.state().scopes.filter(scope => scope.dirty).length, 2);
  f.set({ ...f.read(), project: { model: 'external' } }); await apply(f);
  assert.deepEqual(f.read().project, { model: 'external', enabled: true }); assert.deepEqual(f.read().global, {});
  c.selectScope('global'); await apply(f); assert.equal(f.read().global.enabled, true);
});

test('null is an explicit model value, not an inherit sentinel', async () => {
  const f = fixture(); f.controller.select(1); f.editor(async () => ({ kind: 'set', value: null }));
  const edit = f.controller.beginEdit(); assert.ok(edit); await edit.run(new AbortController().signal); await apply(f);
  assert.equal(Object.hasOwn(f.read().session, 'model'), true); assert.equal(f.read().session.model, null);
  f.controller.inheritSelected(); await apply(f);
  assert.equal(Object.hasOwn(f.read().session, 'model'), false);
  assert.equal(resolveScopedSetting(f.read(), 'model', 'effective').origin, 'managed');
});

test('aborted or stale-target actions cannot apply; failure preserves pending review', async () => {
  const f = fixture(); f.controller.toggleSelected(); const action = f.controller.beginApply(); assert.ok(action);
  const abort = new AbortController(); abort.abort(); await action.run(abort.signal); assert.equal(f.writes(), 0);
  assert.equal(f.controller.state().scopes[0].dirty, true);
  f.set({ ...f.read(), targets: { ...f.read().targets, session: 'another-session' } });
  assert.equal(f.controller.reload(), true); assert.equal(f.controller.beginApply(), null);
  assert.match(f.controller.state().notice, /another target|old target/); assert.equal(f.writes(), 0);
  const failed = fixture(); failed.controller.toggleSelected(); failed.failWrite(); await apply(failed);
  assert.equal(failed.writes(), 0); assert.equal(failed.controller.state().scopes[0].dirty, true);
  assert.match(failed.controller.state().notice, /Storage may already have changed/);
});

test('an asynchronous editor cannot stage after disposal or target drift', async () => {
  const f = fixture(); let finish: (value: ScopedSettingEditResult<string | null>) => void = () => {};
  f.editor(() => new Promise(resolve => { finish = resolve; })); f.controller.select(1);
  const action = f.controller.beginEdit(); assert.ok(action); const running = action.run(new AbortController().signal);
  f.set({ ...f.read(), targets: { ...f.read().targets, session: 'changed-target' } }); finish({ kind: 'set', value: 'stale edit' }); await running;
  assert.equal(f.controller.state().scopes[0].dirty, false); assert.match(f.controller.state().notice, /target changed/);
  const second = f.controller.beginEdit(); assert.ok(second); const pending = second.run(new AbortController().signal);
  f.controller.dispose(); finish({ kind: 'set', value: 'late' }); await pending;
  assert.equal(f.writes(), 0); assert.equal(f.controller.active, false);
});

test('a field may name its own storage target per scope: its row carries it in that scope alone, and no other row has one', () => {
  const f = fixture();
  const stored: ScopedSettingFields<Values> = { ...f.fields, model: { ...f.fields.model, targets: { global: '/elsewhere/model.json' } } };
  const c = new ScopedSettingsController<Values>({ fields: stored, order: f.order, inactive: () => '', adapter: { read: f.read, apply() {}, applied() {} } });
  const targets = (scope: ScopedSettingsScope) => { c.selectScope(scope); return c.state().rows.map(row => [row.id, Object.hasOwn(row, 'target') ? row.target : 'the scope\'s own']); };
  assert.deepEqual(targets('global'), [['enabled', 'the scope\'s own'], ['model', '/elsewhere/model.json'], ['pair', 'the scope\'s own']]);
  for (const scope of ['session', 'project'] as const) assert.deepEqual(targets(scope), [['enabled', 'the scope\'s own'], ['model', 'the scope\'s own'], ['pair', 'the scope\'s own']]);
  assert.equal(c.state().scopes.find(scope => scope.scope === 'global')?.target, '/global', 'the scope\'s target is what it was');
  for (const scope of ['session', 'project', 'global'] as const) { f.controller.selectScope(scope); for (const row of f.controller.state().rows) assert.equal(Object.hasOwn(row, 'target'), false); }
});

test('a field closed in a scope takes no draft and opens no editor there, carries the reason on its row, and is open elsewhere', async () => {
  const f = fixture(); let edits = 0;
  f.set({ ...f.read(), global: { enabled: true, model: 'global-model' } });
  f.editor(async () => { edits++; return { kind: 'set', value: 'edited' }; });
  const closed: ScopedSettingFields<Values> = {
    ...f.fields,
    enabled: { ...f.fields.enabled, closed: { session: 'Set it on the global tab.', project: '' } },
    model: { ...f.fields.model, closed: { global: 'Set by the host.' } },
  };
  let applied = 0;
  const c = new ScopedSettingsController<Values>({ fields: closed, order: f.order, inactive: () => '', adapter: { read: f.read, apply() { applied++; }, applied() {} } });
  const reasons = (scope: ScopedSettingsScope) => { c.selectScope(scope); return c.state().rows.map(row => Object.hasOwn(row, 'closed') ? row.closed : 'open'); };
  assert.deepEqual(reasons('session'), ['Set it on the global tab.', 'open', 'open']);
  assert.deepEqual(reasons('project'), ['open', 'open', 'open'], 'an empty reason is no reason');
  assert.deepEqual(reasons('global'), ['open', 'Set by the host.', 'open']);

  // The closed boolean: neither toggle nor inherit stages, nothing is said beyond the row, and the value is still shown.
  c.selectScope('session'); c.select(0);
  c.toggleSelected(); c.inheritSelected();
  assert.deepEqual(c.pending('session'), []); assert.equal(c.state().notice, ''); assert.equal(c.beginApply(), null);
  assert.equal(c.state().rows[0].checked, true); assert.equal(c.state().rows[0].effectiveText, 'on');
  // The closed value: no editor, no inheritance of the value that is set there.
  c.selectScope('global'); c.select(1);
  assert.equal(c.beginEdit(), null); c.inheritSelected();
  assert.deepEqual(c.pending('global'), []); assert.equal(edits, 0); assert.equal(c.state().rows[1].localText, 'global-model');
  // The same fields where they are open: staged as ever.
  c.select(0); c.toggleSelected();
  assert.deepEqual(c.pending('global'), [{ key: 'enabled', op: 'set', value: false }]);
  c.selectScope('session'); c.select(1);
  const edit = c.beginEdit(); assert.ok(edit); await edit.run(new AbortController().signal);
  assert.deepEqual(c.pending('session'), [{ key: 'model', op: 'set', value: 'edited' }]); assert.equal(edits, 1);
  assert.equal(applied, 0);
  // No field of the fixture names a closed scope: no row has the member.
  for (const scope of ['session', 'project', 'global'] as const) { f.controller.selectScope(scope); for (const row of f.controller.state().rows) assert.equal(Object.hasOwn(row, 'closed'), false); }
});

test('a field that closes while a value waits in its editor stages nothing', async () => {
  const f = fixture(); let reason = '';
  const fields: ScopedSettingFields<Values> = { ...f.fields, model: { ...f.fields.model, get closed() { return { session: reason }; } } };
  f.editor(async () => { reason = 'Closed meanwhile.'; return { kind: 'set', value: 'late' }; });
  const c = new ScopedSettingsController<Values>({ fields, order: f.order, inactive: () => '', adapter: { read: f.read, apply() {}, applied() {} } });
  c.select(1);
  const edit = c.beginEdit(); assert.ok(edit); await edit.run(new AbortController().signal);
  assert.deepEqual(c.pending('session'), []); assert.equal(c.state().rows[1].closed, 'Closed meanwhile.');
});

test('a draft of a field that closes after it was staged is kept and not previewed: its row shows what is saved, and the open drafts beside it are previewed', () => {
  const f = fixture(); let reason = '';
  f.set({ ...f.read(), managed: { enabled: false, model: 'managed' } });
  const fields: ScopedSettingFields<Values> = { ...f.fields, enabled: { ...f.fields.enabled, get closed() { return { global: reason }; } } };
  const notes: boolean[] = [];
  const c = new ScopedSettingsController<Values>({ fields, order: f.order, inactive: (_key, values) => { notes.push(values.enabled); return ''; }, adapter: { read: f.read, apply() {}, applied() {} } });
  c.selectScope('global'); c.toggleSelected(); c.select(1); c.inheritSelected(); c.select(0);
  const shown = () => { notes.length = 0; const row = c.state().rows[0]; return [row.checked, row.localSet, row.effectiveText, row.origin, row.staged, new Set(notes).size === 1 && notes[0]]; };
  assert.deepEqual(shown(), [true, true, 'on', 'global', true, true], 'while the field is open its draft is previewed');
  reason = 'Set by the host.';
  assert.deepEqual(shown(), [false, false, 'off', 'managed', true, false], 'closed: the saved value and its origin, and the note of that value');
  assert.equal(c.state().rows[0].closed, 'Set by the host.');
  assert.deepEqual(c.preview().global, {});
  assert.deepEqual(c.pending('global'), [{ key: 'enabled', op: 'set', value: true }], 'the draft is kept');
  reason = '';
  assert.deepEqual(shown(), [true, true, 'on', 'global', true, true], 'open again, it is previewed again');
});

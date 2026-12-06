import assert from 'node:assert/strict';
import test from 'node:test';
import { Key, matchesKey, visibleWidth, type TUI, type TuiMouseEvent } from '@earendil-works/pi-tui';
import { renderLayoutFrame } from '@earendil-works/pi-tui/dist/layout.js';
import { ScopedSettingsController, scopedBooleanField, applyScopedSettingsChanges, type ScopedSettingFields, type ScopedSettingsSnapshot, type ScopedSettingsAction, type ScopedSettingsKeybindings, type ScopedSettingChange, type ScopedSettingsScope } from '@ponygirls/pi-settings';
import { ScopedSettingsPanel, ScopedSettingsView, type ScopedSettingsViewContext } from '../src/scoped-settings.ts';
import { PLAIN_THEME } from '../src/theme.ts';

const names = ['f00', 'f01', 'f02', 'f03', 'f04', 'f05', 'f06', 'f07', 'f08', 'f09', 'f10', 'f11', 'f12', 'f13', 'f14', 'f15', 'f16', 'f17', 'f18', 'f19', 'f20', 'f21', 'f22', 'f23', 'f24'] as const;
type Values = Record<typeof names[number], boolean>;
const keys: ScopedSettingsKeybindings = { matches(data, action) {
  return action === 'tui.select.cancel' ? matchesKey(data, Key.escape) : action === 'tui.select.confirm' ? matchesKey(data, Key.enter) : action === 'tui.select.up' ? matchesKey(data, Key.up) : matchesKey(data, Key.down);
} };
function fixture(inactive: (key: typeof names[number], effective: Readonly<Values>) => string = () => '') {
  const fields = Object.fromEntries(names.map(name => [name, scopedBooleanField(name, `Description ${name}`)])) as ScopedSettingFields<Values>;
  let snapshot: ScopedSettingsSnapshot<Values> = { defaults: Object.fromEntries(names.map(name => [name, false])) as Values, managed: {}, global: {}, project: {}, session: {}, projectTrusted: true, targets: { global: '/global', project: '/project', session: 'session' } };
  let writes = 0;
  let apply = async (scope: ScopedSettingsScope, changes: readonly ScopedSettingChange<Values>[], signal: AbortSignal): Promise<void> => {
    signal.throwIfAborted(); writes++; snapshot = { ...snapshot, [scope]: applyScopedSettingsChanges(fields, names, snapshot[scope], changes) };
  };
  const controller = new ScopedSettingsController<Values>({ fields, order: names, inactive, adapter: { read: () => snapshot, apply: (scope, changes, signal) => apply(scope, changes, signal), applied() {} } });
  const panels: ScopedSettingsPanel[] = [];
  const context: ScopedSettingsViewContext = { mode: 'tui', hasUI: true, ui: {
    notify() {},
    custom(factory) { return new Promise((resolve, reject) => {
      const component = factory({ requestRender() {} } as unknown as TUI, PLAIN_THEME, keys, resolve);
      if (component instanceof Promise) { reject(new Error('Unexpected async panel factory')); return; }
      assert.ok(component instanceof ScopedSettingsPanel); panels.push(component);
    }); },
  } };
  return { controller, context, panels, writes: () => writes, setApply: (value: typeof apply) => { apply = value; }, read: () => snapshot };
}
function panel(f: ReturnType<typeof fixture>, actions: ScopedSettingsAction[]): ScopedSettingsPanel {
  return new ScopedSettingsPanel({ title: 'Scoped settings', controller: f.controller, theme: PLAIN_THEME, keys, requestRender() {}, runAction: action => { actions.push(action); }, cancel() {} });
}
function click(x: number, y: number, height: number): TuiMouseEvent {
  return { type: 'click', button: 'left', x, y, screenX: x, screenY: y, width: 120, height, shift: false, alt: false, ctrl: false };
}

test('closing revokes controller before synchronous external abort observers', async () => {
  const f = fixture(); const view = new ScopedSettingsView(); let observed: boolean | undefined;
  let started: () => void = () => {}; const entered = new Promise<void>(resolve => { started = resolve; });
  f.setApply((_scope, _changes, signal) => new Promise<void>(resolve => {
    signal.addEventListener('abort', () => { observed = f.controller.active; resolve(); }, { once: true }); started();
  }));
  const showing = view.show(f.context, () => f.controller, { title: 'Scoped settings' });
  f.panels[0].handleInput(' '); f.panels[0].handleInput('\x13');
  await entered; view.dispose(); await showing;
  assert.equal(observed, false); assert.equal(f.writes(), 0);
});

test('controller returned after reentrant factory disposal is also revoked', async () => {
  const f = fixture(); const view = new ScopedSettingsView();
  await view.show(f.context, () => { view.dispose(); return f.controller; }, { title: 'Scoped settings' });
  assert.equal(f.controller.active, false); assert.equal(f.controller.beginApply(), null); assert.equal(f.panels.length, 0);
});

test('first allocated frame routes visible Apply hint, not a hidden row', () => {
  const f = fixture(); const actions: ScopedSettingsAction[] = []; f.controller.toggleSelected(); const p = panel(f, actions);
  const frame = renderLayoutFrame(p, 120, 14, () => {});
  const row = frame.lines.findIndex(line => line.includes('^S save')); assert.ok(row >= 0);
  p.handleMouse(click(frame.lines[row].indexOf('^S save') + 1, row, 14));
  assert.equal(actions.length, 1); assert.equal(actions[0].kind, 'apply');
});

test('a resized frame never applies from coordinates now occupied by a setting row', () => {
  const f = fixture(); const actions: ScopedSettingsAction[] = []; f.controller.toggleSelected(); const p = panel(f, actions);
  renderLayoutFrame(p, 120, 14, () => {}); const small = renderLayoutFrame(p, 120, 14, () => {});
  const row = small.lines.findIndex(line => line.includes('^S save')); assert.ok(row >= 0); const x = small.lines[row].indexOf('^S save') + 1;
  const large = renderLayoutFrame(p, 120, 40, () => {});
  assert.match(large.lines[row], /f\d\d/);
  p.handleMouse(click(x, row, 40)); assert.equal(actions.length, 0);
});

test('press is neutral and preserves the target before click changes a field', () => {
  const f = fixture(); const actions: ScopedSettingsAction[] = []; const p = panel(f, actions);
  renderLayoutFrame(p, 120, 40, () => {}); const frame = renderLayoutFrame(p, 120, 40, () => {});
  const row = frame.lines.findIndex(line => line.includes('f00') && line.includes('[ ]'));
  const event = click(4, row, 40); const press = p.handleMouse({ ...event, type: 'press' });
  assert.equal(press?.handled, true); assert.equal(press?.render, false);
  assert.equal(f.controller.state().rows[0].checked, false); p.handleMouse(event); assert.equal(f.controller.state().rows[0].checked, true);
});

test('a notice that fits the footer is shown once; a longer one is also shown in full', () => {
  const f = fixture(); const p = panel(f, []);
  const occurrences = (lines: readonly string[], text: string): number => lines.filter(line => line.includes(text)).length;
  f.controller.setNotice('Reloaded from storage.'); p.invalidate();
  assert.equal(occurrences(p.render(120), 'Reloaded from storage.'), 1);
  // Truncated in the one-line footer, so the body repeats it wrapped and complete.
  const long = 'Storage may already have changed; reload and review before applying again.';
  f.controller.setNotice(long); p.invalidate();
  const narrow = p.render(30);
  assert.ok(narrow.some(line => line.includes('…')));
  assert.ok(narrow.join(' ').replace(/\s+/g, ' ').includes(long));
});

test('a clean panel is columns, the selected description and the keys that apply; nothing standing', () => {
  const f = fixture(); const p = panel(f, []);
  const lines = p.render(100);
  assert.match(lines[1], /^\s+SETTING\s+HERE\s+EFFECTIVE$/);
  assert.match(lines[2], /^▌ \[ \] f00\s+inherit\s+off · default\s*$/);
  assert.equal(lines.at(-1), '↑↓ select  tab scope  space toggle  esc close');
  const text = lines.join('\n');
  assert.doesNotMatch(text, /configuration intent|Preview includes|Unsaved|Inherit removes|Ctrl-S|Esc /);
  assert.match(text, /Description f00\nApplies to this session only\./);
  f.controller.cycleScope(1); f.controller.cycleScope(1); p.invalidate();
  assert.match(p.render(100).join('\n'), /Saved to \/global/);
});

test('staged changes are marked on their row, tab and footer, and add the keys that now apply', () => {
  const f = fixture(); const p = panel(f, []);
  f.controller.toggleSelected(); p.invalidate();
  const lines = p.render(100);
  assert.match(lines[0], /session\*/);
  assert.match(lines[2], /^▌ \[x\] f00\s+on •\s+on · session\s*$/);
  assert.deepEqual(lines.slice(-2), ['1 unsaved change in session', '↑↓ select  tab scope  space toggle  r inherit  ^S save  esc discard and close']);
  f.controller.cycleScope(1); f.controller.select(1); f.controller.toggleSelected(); f.controller.select(2); f.controller.toggleSelected(); p.invalidate();
  assert.equal(p.render(100).at(-2), '1 unsaved change in session, 2 in project');
});

test('a more specific scope overriding the selected one is said on the row and in the detail', async () => {
  const f = fixture(); const p = panel(f, []);
  f.controller.toggleSelected(); const save = f.controller.beginApply(); assert.ok(save !== null); await save.run(new AbortController().signal);
  f.controller.cycleScope(1); f.controller.cycleScope(1); p.invalidate();
  const text = p.render(100).join('\n');
  assert.match(text, /\[ \] f00\s+inherit\s+on · session/);
  assert.match(text, /A session setting overrides this scope \(off here\)\./);
});

test('prerequisite notes follow their row; an unmet one on a switched-on setting is repeated in the detail', () => {
  const f = fixture((key, effective) => key === 'f01' && !effective.f00 ? 'needs f00' : '');
  const p = panel(f, []);
  assert.match(p.render(100)[3], /\[ \] f01\s+inherit\s+off · default\s+needs f00$/);
  f.controller.select(1); f.controller.toggleSelected(); p.invalidate();
  const lines = p.render(100);
  assert.match(lines[3], /\[x\] f01\s+on •\s+on · session\s+needs f00\s*$/);
  assert.ok(lines.includes('needs f00'));
});

test('no rendered line exceeds the width, including value-length labels', () => {
  const f = fixture(() => 'needs a prerequisite with a long explanation'); const p = panel(f, []);
  f.controller.toggleSelected(); f.controller.setNotice('n'.repeat(300)); p.invalidate();
  for (const width of [24, 40, 60, 80, 120, 170]) {
    for (const line of p.render(width)) assert.ok(visibleWidth(line) <= width, `${width}: ${line}`);
  }
});

type StoredValues = { capture: boolean; model: string; upload: boolean };
const storedOrder = ['capture', 'model', 'upload'] as const;
/** A dialog of three rows; `upload` is a field of its own so that a test can give it a storage target. */
function storedPanel(upload: ScopedSettingFields<StoredValues>['upload']) {
  const fields: ScopedSettingFields<StoredValues> = {
    capture: scopedBooleanField('Capture', 'Records the session.'),
    model: { kind: 'value', label: 'Model', description: 'One complete value.', decode: value => String(value), equals: (a, b) => a === b, format: value => value, edit: async () => ({ kind: 'cancel' }) },
    upload,
  };
  const snapshot: ScopedSettingsSnapshot<StoredValues> = { defaults: { capture: false, model: 'none', upload: false }, managed: { model: 'managed-model' }, global: { capture: true }, project: { upload: true }, session: {},
    projectTrusted: true, targets: { global: '/agent/settings.json', project: '/project/.pi/settings.json', session: 'session-one' } };
  const controller = new ScopedSettingsController<StoredValues>({ fields, order: storedOrder, inactive: (key, effective) => key === 'upload' && effective.upload ? 'needs a destination' : '',
    adapter: { read: () => snapshot, apply() {}, applied() {} } });
  const p = new ScopedSettingsPanel({ title: 'Fixture settings', controller, theme: PLAIN_THEME, keys, requestRender() {}, runAction() {}, cancel() {} });
  const frame = (scope: ScopedSettingsScope, row: typeof storedOrder[number]): string[] => {
    controller.selectScope(scope); controller.select(storedOrder.indexOf(row)); p.invalidate();
    return p.render(72);
  };
  return { controller, panel: p, frame };
}
const STORED_HEAD = ['── Fixture settings   session   project   global  ──────────────────────', '      SETTING       HERE     EFFECTIVE'];
const STORED_RULE = '────────────────────────────────────────────────────────────────────────';
const TOGGLE = '↑↓ select  tab scope  space toggle  esc close', TOGGLE_OWN = '↑↓ select  tab scope  space toggle  r inherit  esc close', EDIT = '↑↓ select  tab scope  ⏎ edit  esc close';
const SELECTED_PAD = { capture: ' '.repeat(32), model: ' '.repeat(20), upload: ' '.repeat(10) };
/** The frames of the fixture dialog as the panel rendered them before a field could name a storage target. */
function storedFrames(): Record<`${ScopedSettingsScope}/${typeof storedOrder[number]}`, string[]> {
  const rows = (selected: typeof storedOrder[number], capture: string, upload: string): string[] => [
    [`[x] Capture       ${capture}  on · global`, 'capture'], [' ✎  Model         inherit  managed-model · managed', 'model'], [upload, 'upload'],
  ].map(([text, row]) => row === selected ? `▌ ${text}${SELECTED_PAD[selected]}` : `  ${text}`);
  const session = (selected: typeof storedOrder[number]) => rows(selected, 'inherit', '[x] Upload        inherit  on · project  needs a destination');
  const project = (selected: typeof storedOrder[number]) => rows(selected, 'inherit', '[x] Upload        on       on · project  needs a destination');
  const global = (selected: typeof storedOrder[number]) => rows(selected, 'on     ', '[ ] Upload        inherit  on · project  needs a destination');
  return {
    'session/capture': [...STORED_HEAD, ...session('capture'), STORED_RULE, 'Records the session.', 'Applies to this session only.', TOGGLE],
    'session/model': [...STORED_HEAD, ...session('model'), STORED_RULE, 'One complete value.', 'Now: managed-model (managed)', 'Applies to this session only.', EDIT],
    'session/upload': [...STORED_HEAD, ...session('upload'), STORED_RULE, 'Sends what was recorded.', 'needs a destination', 'Applies to this session only.', TOGGLE],
    'project/capture': [...STORED_HEAD, ...project('capture'), STORED_RULE, 'Records the session.', 'Saved to /project/.pi/settings.json', TOGGLE],
    'project/model': [...STORED_HEAD, ...project('model'), STORED_RULE, 'One complete value.', 'Now: managed-model (managed)', 'Saved to /project/.pi/settings.json', EDIT],
    'project/upload': [...STORED_HEAD, ...project('upload'), STORED_RULE, 'Sends what was recorded.', 'needs a destination', 'Saved to /project/.pi/settings.json', TOGGLE_OWN],
    'global/capture': [...STORED_HEAD, ...global('capture'), STORED_RULE, 'Records the session.', 'Saved to /agent/settings.json', TOGGLE_OWN],
    'global/model': [...STORED_HEAD, ...global('model'), STORED_RULE, 'One complete value.', 'Now: managed-model (managed)', 'Saved to /agent/settings.json', EDIT],
    'global/upload': [...STORED_HEAD, ...global('upload'), STORED_RULE, 'Sends what was recorded.', 'A project setting overrides this scope (off here).', 'needs a destination', 'Saved to /agent/settings.json', TOGGLE],
  };
}
const STORED_SCOPES: readonly ScopedSettingsScope[] = ['session', 'project', 'global'];

test('a dialog whose fields name no storage target renders every tab and row as before, byte for byte', () => {
  const f = storedPanel(scopedBooleanField('Upload', 'Sends what was recorded.')), expected = storedFrames();
  for (const scope of STORED_SCOPES) for (const row of storedOrder) assert.deepEqual(f.frame(scope, row), expected[`${scope}/${row}`], `${scope}/${row}`);
  for (const scope of STORED_SCOPES) { f.controller.selectScope(scope); for (const row of f.controller.state().rows) assert.equal(Object.hasOwn(row, 'target'), false); }
});

test('a field that names its own storage target for a scope replaces that tab\'s storage line while its row is selected, and nothing else', () => {
  const f = storedPanel({ ...scopedBooleanField('Upload', 'Sends what was recorded.'), targets: { global: '/agent/upload.json' } }), expected = storedFrames();
  for (const scope of STORED_SCOPES) for (const row of storedOrder) {
    const frame = expected[`${scope}/${row}`];
    assert.deepEqual(f.frame(scope, row), scope === 'global' && row === 'upload' ? frame.map(line => line === 'Saved to /agent/settings.json' ? 'Saved to /agent/upload.json' : line) : frame, `${scope}/${row}`);
  }
  assert.ok(f.frame('global', 'upload').includes('Saved to /agent/upload.json'));
  const everywhere = storedPanel({ ...scopedBooleanField('Upload', 'Sends what was recorded.'), targets: { session: '/state/session.json', project: '/state/project.json' } });
  assert.ok(everywhere.frame('session', 'upload').includes('Saved to /state/session.json'));
  assert.equal(everywhere.frame('session', 'upload').includes('Applies to this session only.'), false);
  assert.ok(everywhere.frame('project', 'upload').includes('Saved to /state/project.json'));
  assert.deepEqual(everywhere.frame('global', 'upload'), expected['global/upload'], 'a scope the field names no target for shows the tab\'s own');
  assert.deepEqual(everywhere.frame('session', 'capture'), expected['session/capture']);
});

const ESCAPE_ONLY = '↑↓ select  tab scope  esc close';
const ELSEWHERE = 'One switch for the whole account: set it on the global tab.';

test('a row closed in a scope shows a dot under HERE, its reason in place of the storage line and no key that changes it; every other frame is as before', () => {
  const f = storedPanel({ ...scopedBooleanField('Upload', 'Sends what was recorded.'), closed: { session: ELSEWHERE, project: ELSEWHERE } }), expected = storedFrames();
  const dotted = (line: string): string => line.replace(/Upload {8}(inherit|on {5})/, 'Upload        ·      ');
  for (const scope of STORED_SCOPES) for (const row of storedOrder) {
    const before = expected[`${scope}/${row}`];
    if (scope === 'global') { assert.deepEqual(f.frame(scope, row), before, `${scope}/${row}`); continue; }
    const rows = before.map(dotted);
    assert.notDeepEqual(rows, before, 'the fixture has the cell that the dot replaces');
    assert.deepEqual(f.frame(scope, row), row !== 'upload' ? rows
      : rows.map(line => line === 'Applies to this session only.' || line === 'Saved to /project/.pi/settings.json' ? ELSEWHERE : line === TOGGLE || line === TOGGLE_OWN ? ESCAPE_ONLY : line), `${scope}/${row}`);
  }
  assert.ok(f.frame('project', 'upload').includes(ELSEWHERE));
  assert.equal(f.frame('project', 'upload').at(-1), ESCAPE_ONLY, 'a value set in the closed scope offers no inherit either');
});

test('no key and no click changes a closed row, and each still changes an open one', () => {
  const actions: ScopedSettingsAction[] = [];
  const fields: ScopedSettingFields<StoredValues> = {
    capture: scopedBooleanField('Capture', 'Records the session.'),
    model: { kind: 'value', label: 'Model', description: 'One complete value.', decode: value => String(value), equals: (a, b) => a === b, format: value => value, edit: async () => ({ kind: 'cancel' }),
      closed: { project: 'Set by the host.' } },
    upload: { ...scopedBooleanField('Upload', 'Sends what was recorded.'), closed: { project: ELSEWHERE } },
  };
  const snapshot: ScopedSettingsSnapshot<StoredValues> = { defaults: { capture: false, model: 'none', upload: false }, managed: {}, global: {}, project: { upload: true, model: 'a-long-model-name' }, session: {},
    projectTrusted: true, targets: { global: '/agent/settings.json', project: '/project/.pi/settings.json', session: 'session-one' } };
  const controller = new ScopedSettingsController<StoredValues>({ fields, order: storedOrder, inactive: () => '', adapter: { read: () => snapshot, apply() {}, applied() {} } });
  const p = new ScopedSettingsPanel({ title: 'Fixture settings', controller, theme: PLAIN_THEME, keys, requestRender() {}, runAction: action => { actions.push(action); }, cancel() {} });
  const at = (scope: ScopedSettingsScope, row: typeof storedOrder[number]) => { controller.selectScope(scope); controller.select(storedOrder.indexOf(row)); p.invalidate(); renderLayoutFrame(p, 72, 14, () => {}); return renderLayoutFrame(p, 72, 14, () => {}); };
  for (const row of ['upload', 'model'] as const) {
    const frame = at('project', row);
    for (const key of [' ', '\r', 'r', 'e', 'p']) p.handleInput(key);
    p.handleMouse(click(4, frame.lines.findIndex(line => line.includes(row === 'upload' ? 'Upload' : 'Model')), 14));
    assert.deepEqual(controller.pending('project'), [], row); assert.equal(actions.length, 0, row);
    assert.equal(controller.state().scopes.some(scope => scope.dirty), false);
  }
  // The value that a closed row has in the scope is not shown, and takes no room: the HERE column keeps its least width.
  assert.equal(at('project', 'capture').lines[1].trimEnd(), STORED_HEAD[1]);
  at('session', 'upload'); p.handleInput(' ');
  assert.deepEqual(controller.pending('session'), [{ key: 'upload', op: 'set', value: false }]);
  at('session', 'model'); p.handleInput('e');
  assert.equal(actions.length, 1); assert.equal(actions[0].kind, 'edit');
});

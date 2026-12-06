import assert from 'node:assert/strict';
import test from 'node:test';
import { randomUUID } from 'node:crypto';
import {
  chmodSync, existsSync, mkdirSync, mkdtempSync,
  readFileSync, rmSync, symlinkSync, writeFileSync,
} from 'node:fs';
import { join } from 'node:path';
import { tmpdir } from 'node:os';
import { SessionManager } from '@earendil-works/pi-coding-agent';
import registerHistorian from '../index.ts';
import { PLAIN_THEME, ScopedSettingsPanel } from '@ponygirls/pi-ui';
import {
  ENABLED_TYPE, FOCUS_TYPE, MODEL_TYPE, PreferenceStore, UPLOAD_TYPE,
} from '../src/preferences.ts';
import { digest } from '../src/evidence.ts';
import { ProjectSettings } from '../src/project-settings.ts';
import { ChroniclePreferences } from '../src/chronicle-preferences.ts';
import {
  createHistorianSettingsController,
} from '../src/settings-view.ts';

const managedModel = Object.freeze({
  provider: 'fixture-a', id: 'managed', thinking: 'off',
});
const candidateModel = Object.freeze({
  provider: 'fixture-b', id: 'candidate', thinking: 'high',
});

async function eventually(check) {
  const deadline = Date.now() + 5000;
  while (!check()) {
    if (Date.now() > deadline) throw new Error('Fixture deadline');
    await new Promise(resolve => setTimeout(resolve, 5));
  }
}

function uiFixture() {
  const h = {
    panels: [], notices: [], inputs: [], inputValues: [],
    confirmations: [],
  };
  const theme = {
    fg: (_color, value) => value,
    bg: (_color, value) => value,
    bold: value => value,
  };
  const keys = {
    matches(data, action) {
      return data === {
        'tui.select.up': '\x1b[A',
        'tui.select.down': '\x1b[B',
        'tui.select.confirm': '\r',
        'tui.select.cancel': '\x1b',
      }[action];
    },
  };
  h.ui = {
    setWidget() {},
    notify(message, level) { h.notices.push({ message, level }); },
    async input(title, placeholder, options) {
      h.inputs.push({ title, placeholder, signal: options.signal });
      return h.inputValues.shift();
    },
    custom(factory, options) {
      return new Promise((resolve, reject) => {
        const record = { component: null, closed: false };
        const done = value => {
          if (record.closed) return;
          record.closed = true;
          record.component?.dispose?.();
          resolve(value);
        };
        try {
          record.component = factory(
            { terminal: { rows: 40 }, requestRender() {} },
            theme, keys, done,
          );
          h.panels.push(record);
          record.component.render(100);
          // A pane that asks the operator to confirm: no Historian setting opens one.
          if (options !== undefined && options.blocked?.kind === 'permission') {
            h.confirmations.push(options.blocked.message);
            reject(new Error(`Unexpected confirmation: ${options.blocked.message}`));
          }
        } catch (error) {
          reject(error);
        }
      });
    },
  };
  return h;
}

function adapterFixture(t) {
  const directory = mkdtempSync(join(tmpdir(), 'historian-ui-'));
  const agentDir = join(directory, 'agent');
  const cwd = join(directory, 'project');
  mkdirSync(agentDir);
  mkdirSync(cwd);

  const managedPath = join(agentDir, 'historian-defaults.json');
  const journalRoot = join(agentDir, 'managed-journals');
  const managedBytes = JSON.stringify({
    version: 1, journalRoot, model: managedModel,
  });
  writeFileSync(managedPath, managedBytes);

  const preferences = new PreferenceStore(
    join(agentDir, 'historian.json'),
  );
  const chronicle = new ChroniclePreferences(
    join(agentDir, 'historian-chronicle.json'),
  );
  const manager = SessionManager.inMemory();
  const dialogs = uiFixture();
  const state = { current: true, trusted: true, beforeApply() {}, beforeAppend() {}, token: randomUUID };
  const ctx = {
    cwd, mode: 'tui', hasUI: true,
    isProjectTrusted: () => state.trusted,
    sessionManager: manager,
    ui: dialogs.ui,
  };
  const owner = new ProjectSettings(
    {
      appendEntry(type, data) {
        state.beforeAppend(type);
        manager.appendCustomEntry(type, data);
      },
    },
    preferences,
    cwd,
    () => state.current,
    { token: () => state.token() },
    chronicle,
  );
  const controllers = [];
  const applyRequests = [];
  const applied = [];
  const callbacks = {
    current: () => state.current,
    read: () => owner.settingsSnapshot(ctx),
    async apply(scope, changes, signal, target) {
      applyRequests.push({ scope, changes, signal, target });
      state.beforeApply();
      owner.applyScoped(
        ctx, scope, changes, signal, target,
      );
    },
    applied(snapshot, scope) { applied.push({ snapshot, scope }); },
  };
  const projectTarget = owner.read(ctx, null).projectSnapshot.target;

  t.after(() => {
    state.current = false;
    for (const controller of controllers) controller.dispose();
    owner.dispose();
    rmSync(directory, { recursive: true, force: true });
  });

  return {
    directory, agentDir, preferences, chronicle, manager, dialogs, state, ctx, owner,
    callbacks, applied, applyRequests, managedPath, managedBytes,
    journalRoot, projectTarget,
    make() {
      const controller = createHistorianSettingsController(callbacks, ctx);
      controllers.push(controller);
      return controller;
    },
  };
}

function select(controller, id) {
  const index = controller.state().rows.findIndex(row => row.id === id);
  assert.ok(index >= 0, `Missing Historian field ${id}`);
  controller.select(index);
}

function row(controller, id) {
  const result = controller.state().rows.find(item => item.id === id);
  assert.ok(result, `Missing Historian field ${id}`);
  return result;
}

async function run(action) {
  assert.ok(action, 'Expected external settings action');
  await action.run(new AbortController().signal);
}

async function edit(controller, dialogs, field, value) {
  select(controller, field);
  dialogs.inputValues.push(value);
  await run(controller.beginEdit());
}

async function stageOn(f, scope) {
  const controller = f.make();
  controller.selectScope(scope);
  await edit(
    controller, f.dialogs, 'model',
    'fixture-b candidate high',
  );
  await edit(controller, f.dialogs, 'focus', 'Candidate-only focus');
  select(controller, 'enabled');
  controller.toggleSelected();
  return controller;
}

/** The fixture without a managed model: no scope has one. */
function withoutModel(f) {
  f.managedBytes = JSON.stringify({ version: 1, journalRoot: f.journalRoot, model: null });
  writeFileSync(f.managedPath, f.managedBytes);
}

function assertUntouched(f) {
  assert.equal(existsSync(f.preferences.path), false);
  assert.deepEqual(f.preferences.readOverrides(), {});
  assert.equal(
    f.manager.getEntries().filter(entry => entry.type === 'custom').length,
    0,
  );
  assert.equal(existsSync(f.projectTarget), false);
  assert.equal(readFileSync(f.managedPath, 'utf8'), f.managedBytes);
}

test('managed model/root are truthful read-only UI metadata', async t => {
  const f = adapterFixture(t);
  const controller = f.make();

  assert.deepEqual(
    controller.state().rows.map(item => item.id),
    ['enabled', 'model', 'focus', 'upload'],
  );
  assert.equal(row(controller, 'model').origin, 'managed');
  assert.equal(row(controller, 'model').localSet, false);
  assert.match(row(controller, 'model').description, /read-only/);
  assert.ok(
    row(controller, 'model').description.includes('fixture-a/managed'),
  );
  assert.ok(
    row(controller, 'enabled').description.includes(f.journalRoot),
  );
  assert.match(row(controller, 'enabled').description, /read-only/);
  assert.equal(row(controller, 'enabled').checked, false);
  assert.equal(row(controller, 'enabled').inactive, '', 'a switched-off row needs no note');
  assertUntouched(f);

  controller.selectScope('global');
  await edit(controller, f.dialogs, 'focus', 'Writable global focus');
  await run(controller.beginApply());

  assert.deepEqual(f.preferences.readOverrides(), {
    focus: 'Writable global focus',
  });
  assert.deepEqual(f.preferences.read().model, managedModel);
  assert.equal(f.preferences.journalRoot(), f.journalRoot);
  assert.equal(readFileSync(f.managedPath, 'utf8'), f.managedBytes);
  assert.equal(f.dialogs.confirmations.length, 0);
});

for (const scope of ['global', 'session', 'project']) {
  test(`${scope}: Apply writes the staged model/focus/ON and shows no confirmation`, async t => {
    const f = adapterFixture(t);
    const controller = await stageOn(f, scope);

    assert.equal(controller.pending(scope).length, 3);
    assert.equal(f.applyRequests.length, 0);
    assertUntouched(f);
    const inputs = f.dialogs.inputs.length;

    await run(controller.beginApply());

    assert.equal(f.dialogs.confirmations.length, 0);
    assert.equal(f.dialogs.panels.length, 0);
    assert.equal(f.dialogs.inputs.length, inputs);
    assert.equal(f.applyRequests.length, 1);
    assert.equal(f.applyRequests[0].scope, scope);
    assert.ok(f.applyRequests[0].signal instanceof AbortSignal);
    assert.equal(f.applied.length, 1);
    assert.deepEqual(controller.pending(scope), []);
    assert.equal(row(controller, 'enabled').inactive, '', 'capture runs: the switch needs nothing more');

    const actual = f.owner.read(f.ctx, null);
    assert.equal(actual.enabled, true);
    assert.equal(actual.enabledSource, scope);
    assert.deepEqual(actual.model, candidateModel);
    assert.equal(actual.focus, 'Candidate-only focus');

    const records = f.manager.getEntries().filter(entry => entry.type === 'custom').map(entry => entry.customType);
    assert.deepEqual(records, scope === 'session' ? [MODEL_TYPE, FOCUS_TYPE, ENABLED_TYPE] : []);
    assert.equal(existsSync(f.projectTarget), scope === 'project');
    if (scope === 'global') {
      assert.deepEqual(JSON.parse(readFileSync(f.preferences.path, 'utf8')), {
        version: 2, enabled: true, model: candidateModel, focus: 'Candidate-only focus',
        enabledGeneration: 1, approvedModel: null,
      });
    } else {
      assert.equal(existsSync(f.preferences.path), false);
    }

    if (scope === 'project') {
      const document = JSON.parse(
        readFileSync(f.projectTarget, 'utf8'),
      );
      assert.deepEqual(Object.keys(document).sort(), ['enabled', 'enabledGeneration', 'focus', 'model', 'revision', 'version']);
    }

    assert.equal(readFileSync(f.managedPath, 'utf8'), f.managedBytes);
  });

  for (const outcome of ['an abort', 'a missing model']) {
    test(`${scope}: ${outcome} keeps the mixed draft and writes nothing`, async t => {
      const f = adapterFixture(t);
      let controller;
      if (outcome === 'an abort') {
        controller = await stageOn(f, scope);
      } else {
        withoutModel(f);
        controller = f.make();
        controller.selectScope(scope);
        await edit(controller, f.dialogs, 'focus', 'Candidate-only focus');
        select(controller, 'enabled');
        controller.toggleSelected();
        assert.equal(row(controller, 'enabled').inactive, 'needs a model');
      }
      const pending = structuredClone(controller.pending(scope));

      const action = controller.beginApply();
      assert.ok(action);
      const abort = new AbortController();
      if (outcome === 'an abort') f.state.beforeApply = () => abort.abort();
      await action.run(abort.signal);

      assert.equal(f.applyRequests.length, 1);
      assert.equal(f.applyRequests[0].signal, abort.signal);
      assert.deepEqual(controller.pending(scope), pending);
      assert.equal(f.applied.length, 0);
      assert.equal(f.dialogs.confirmations.length, 0);
      assert.match(
        controller.state().notice,
        outcome === 'an abort' ? /cancel|abort|did not complete/i : /Configure a Historian model before/,
      );
      assertUntouched(f);
    });
  }
}

test('the row note says what capture still needs, on the switch only', async t => {
  const f = adapterFixture(t);
  const controller = await stageOn(f, 'session');

  assert.equal(row(controller, 'enabled').checked, true);
  assert.match(
    row(controller, 'enabled').inactive,
    /^not running yet \(runtime off by (global|project|session) setting\)$/,
  );
  assert.equal(row(controller, 'model').inactive, '');
  assert.equal(row(controller, 'focus').inactive, '');
  for (const item of controller.state().rows) assert.doesNotMatch(`${item.description} ${item.inactive}`, /approv|consent|disclos|grant|project on/i);
});

test('cancelled owner editors preserve existing drafts, not inheritance', async t => {
  const f = adapterFixture(t);
  const controller = f.make();

  await edit(controller, f.dialogs, 'focus', 'Retained draft');
  const before = structuredClone(controller.pending('session'));

  await edit(controller, f.dialogs, 'model', undefined);
  await edit(controller, f.dialogs, 'focus', undefined);

  assert.deepEqual(controller.pending('session'), before);
  assert.equal(f.dialogs.confirmations.length, 0);
  assert.equal(f.applyRequests.length, 0);
  assertUntouched(f);
});

test('project draft is pinned to its target and cannot move with cwd', async t => {
  const f = adapterFixture(t);
  const controller = f.make();
  controller.selectScope('project');
  await edit(controller, f.dialogs, 'focus', 'Old target draft');

  const nextCwd = join(f.directory, 'other-project');
  mkdirSync(nextCwd);
  f.ctx.cwd = nextCwd;

  assert.equal(controller.reload(), true);
  const project = controller.state().scopes.find(
    item => item.scope === 'project',
  );
  assert.equal(project.editable, false);
  assert.match(project.reason, /another target/i);
  assert.equal(controller.beginApply(), null);
  assert.equal(controller.pending('project').length, 1);
  assert.equal(f.applyRequests.length, 0);
  assert.equal(f.dialogs.confirmations.length, 0);
  assert.equal(existsSync(f.projectTarget), false);
  assert.equal(
    existsSync(f.owner.read(f.ctx, null).projectSnapshot.target),
    false,
  );
});

test('untrusted project data is ignored and cannot launch an editor', t => {
  const f = adapterFixture(t);
  mkdirSync(join(f.ctx.cwd, '.pi'), { recursive: true });
  writeFileSync(f.projectTarget, '{malformed project document');
  f.state.trusted = false;

  const controller = f.make();
  const project = controller.state().scopes.find(
    item => item.scope === 'project',
  );
  assert.equal(project.editable, false);
  assert.match(project.reason, /trusted/i);

  controller.selectScope('project');
  select(controller, 'focus');
  assert.equal(controller.beginEdit(), null);
  assert.deepEqual(controller.pending('project'), []);
  assert.equal(f.dialogs.inputs.length, 0);
  assert.equal(f.dialogs.confirmations.length, 0);
  assert.equal(
    readFileSync(f.projectTarget, 'utf8'),
    '{malformed project document',
  );
});

test('authoritative read failures block Apply and preserve owner drafts', async t => {
  const f = adapterFixture(t);
  const controller = f.make();
  await edit(controller, f.dialogs, 'focus', 'Unsaved focus');
  const pending = structuredClone(controller.pending('session'));

  writeFileSync(f.preferences.path, '{');
  assert.equal(controller.reload(), false);
  assert.match(controller.state().notice, /reload failed/i);

  await run(controller.beginApply());

  assert.deepEqual(controller.pending('session'), pending);
  assert.equal(f.applyRequests.length, 0);
  assert.equal(f.dialogs.confirmations.length, 0);
  assert.equal(f.applied.length, 0);
  assert.equal(readFileSync(f.preferences.path, 'utf8'), '{');
  assert.match(controller.state().notice, /refresh failed/i);
  assert.throws(() => f.make(), /Invalid Historian defaults/);
});

const UPLOAD_COVERAGE = 'Only summaries committed while it is on are uploaded.';
const NO_DESTINATION = `No destination is configured: /historian chronicle configure URL TOKEN_FILE sets one. ${UPLOAD_COVERAGE}`;
const SYNTHETIC_TOKEN = 'synthetic-secret-'.repeat(4);

/** A complete destination with a readable token file; the global upload switch is not set. */
function withDestination(f) {
  const tokenFile = join(f.agentDir, 'token');
  writeFileSync(tokenFile, SYNTHETIC_TOKEN, { mode: 0o600 });
  f.chronicle.update(current => ({ ...current, endpoint: 'https://chronicle.example', tokenFile, collectorNamespace: 'historian-fixture' }));
  return tokenFile;
}
const storedUpload = f => existsSync(f.chronicle.path) ? JSON.parse(readFileSync(f.chronicle.path, 'utf8')) : null;
const customTypes = f => f.manager.getEntries().filter(entry => entry.type === 'custom').map(entry => entry.customType);
/**
 * Runs `action` once, at the first currency check of the settings owner at which `condition` holds. The owner checks
 * between the writes of one Apply, so a condition on what the first write left runs the action before the second.
 */
function onceBetweenWrites(f, condition, action) {
  let current = true, done = false;
  Object.defineProperty(f.state, 'current', { configurable: true, set(value) { current = value; },
    get() { if (!done && condition()) { done = true; action(); } return current; } });
}
/** A directory mode under which no file can be created or replaced in it; what it holds stays readable. */
const NO_NEW_FILES = 0o500, PRIVATE_DIRECTORY = 0o700;
const uploadCells = (controller, scope) => {
  controller.selectScope(scope);
  const { checked, localText, effectiveText, origin, inactive, staged } = row(controller, 'upload');
  return { checked, localText, effectiveText, origin, inactive, staged };
};

test('the fourth row is the Chronicle upload switch: without a destination it says how to configure one, staged on it notes the need, and its Apply is refused and saves nothing', async t => {
  const f = adapterFixture(t);
  const controller = f.make();
  const upload = row(controller, 'upload');
  assert.deepEqual([controller.state().rows.map(item => item.id).indexOf('upload'), upload.label, upload.kind, upload.description], [3, 'Chronicle upload', 'boolean', NO_DESTINATION]);
  assert.deepEqual(uploadCells(controller, 'session'), { checked: false, localText: 'inherit', effectiveText: 'off', origin: 'default', inactive: '', staged: false });
  select(controller, 'upload'); controller.toggleSelected();
  assert.deepEqual(uploadCells(controller, 'session'), { checked: true, localText: 'on', effectiveText: 'on', origin: 'session', inactive: 'needs a destination', staged: true });
  assert.equal(row(controller, 'enabled').inactive, '', 'the note is the upload row\'s alone');
  await run(controller.beginApply());
  assert.match(controller.state().notice, /^Apply did not complete: Error: No Chronicle destination is configured: \/historian chronicle configure URL TOKEN_FILE sets one\./);
  assert.equal(controller.pending('session').length, 1);
  assert.equal(storedUpload(f), null);
  assertUntouched(f);
});

for (const scope of ['session', 'project', 'global']) test(`${scope} tab: space stages the upload switch, ^S saves it in that scope alone, r inherits it again`, async t => {
  const f = adapterFixture(t); withDestination(f);
  const controller = f.make();
  assert.equal(row(controller, 'upload').description,
    `Uploads the summaries that this session commits to chronicle.example. ${UPLOAD_COVERAGE} Switching it on in any scope also stores the fingerprint of the token in ${f.chronicle.path}.`);
  const where = () => ({ records: customTypes(f), project: existsSync(f.projectTarget) ? JSON.parse(readFileSync(f.projectTarget, 'utf8')).upload : null, global: storedUpload(f).enabled, capture: existsSync(f.preferences.path) });
  controller.selectScope(scope); select(controller, 'upload'); controller.toggleSelected();
  assert.deepEqual(uploadCells(controller, scope), { checked: true, localText: 'on', effectiveText: 'on', origin: scope, inactive: '', staged: true });
  await run(controller.beginApply());
  assert.equal(controller.state().notice, `Saved ${scope}; other scopes' drafts retained.`);
  assert.deepEqual(uploadCells(controller, scope), { checked: true, localText: 'on', effectiveText: 'on', origin: scope, inactive: '', staged: false });
  assert.deepEqual(where(), { records: scope === 'session' ? [UPLOAD_TYPE] : [], project: scope === 'project' ? true : null, global: scope === 'global' ? true : undefined, capture: false });
  assert.equal(storedUpload(f).tokenHash, digest(SYNTHETIC_TOKEN), 'ON in any scope stores the fingerprint of the token');
  for (const other of ['session', 'project', 'global'].filter(tab => tab !== scope)) assert.equal(uploadCells(controller, other).localText, 'inherit');

  controller.selectScope(scope); select(controller, 'upload'); controller.toggleSelected();
  await run(controller.beginApply());
  assert.deepEqual(uploadCells(controller, scope), { checked: false, localText: 'off', effectiveText: 'off', origin: scope, inactive: '', staged: false });
  controller.inheritSelected();
  await run(controller.beginApply());
  assert.deepEqual(uploadCells(controller, scope), { checked: false, localText: 'inherit', effectiveText: 'off', origin: 'default', inactive: '', staged: false });
  assert.deepEqual(where(), { records: scope === 'session' ? [UPLOAD_TYPE, UPLOAD_TYPE, UPLOAD_TYPE] : [], project: scope === 'project' ? undefined : null, global: undefined, capture: false });
  assert.equal(f.dialogs.confirmations.length, 0);
});

for (const scope of ['session', 'project', 'global']) test(`${scope} tab: one Apply saves a capture setting and the upload switch, the capture setting first`, async t => {
  const f = adapterFixture(t); withDestination(f);
  const controller = f.make(), order = [];
  f.state.beforeAppend = type => order.push(type);
  controller.selectScope(scope);
  select(controller, 'upload'); controller.toggleSelected();
  await edit(controller, f.dialogs, 'focus', 'Saved with the switch');
  await run(controller.beginApply());
  assert.equal(controller.state().notice, `Saved ${scope}; other scopes' drafts retained.`);
  assert.deepEqual([f.owner.read(f.ctx, null).focus, f.owner.read(f.ctx, null).focusSource, uploadCells(controller, scope).origin], ['Saved with the switch', scope, scope]);
  if (scope === 'session') assert.deepEqual(order, [FOCUS_TYPE, UPLOAD_TYPE]);
  if (scope === 'project') assert.deepEqual([JSON.parse(readFileSync(f.projectTarget, 'utf8')).focus, JSON.parse(readFileSync(f.projectTarget, 'utf8')).upload], ['Saved with the switch', true]);
  if (scope === 'global') assert.deepEqual([f.preferences.readOverrides(), storedUpload(f).enabled], [{ focus: 'Saved with the switch' }, true]);
});

test('an Apply whose upload record fails says that the other settings were saved, keeps the draft and shows the saved state', async t => {
  const f = adapterFixture(t); withDestination(f);
  const controller = f.make();
  f.state.beforeAppend = type => { if (type === UPLOAD_TYPE) throw new Error('Synthetic journal failure'); };
  select(controller, 'upload'); controller.toggleSelected();
  await edit(controller, f.dialogs, 'focus', 'Saved before the failure');
  await run(controller.beginApply());
  assert.match(controller.state().notice,
    /^Apply did not complete: Error: The other settings of this Apply were saved; Chronicle upload was not: Synthetic journal failure\. Saved state was refreshed\./);
  assert.deepEqual([customTypes(f), f.owner.read(f.ctx, null).focus, controller.pending('session').length, f.applied.length], [[FOCUS_TYPE], 'Saved before the failure', 2, 0]);
});

test('upload settings that cannot be read leave the dialog and the capture settings usable; the row says so and its ON is refused', async t => {
  const f = adapterFixture(t);
  writeFileSync(f.chronicle.path, '{');
  const controller = f.make();
  assert.match(row(controller, 'upload').description, /^Nothing is uploaded while the upload settings cannot be read: Invalid Historian Chronicle preferences in /);
  await edit(controller, f.dialogs, 'focus', 'Saved beside unreadable upload settings');
  await run(controller.beginApply());
  assert.deepEqual([customTypes(f), f.owner.read(f.ctx, null).focus], [[FOCUS_TYPE], 'Saved beside unreadable upload settings']);
  select(controller, 'upload'); controller.toggleSelected();
  assert.equal(row(controller, 'upload').inactive, 'upload settings unreadable');
  await run(controller.beginApply());
  assert.match(controller.state().notice, /^Apply did not complete: Error: Invalid Historian Chronicle preferences in /);
  assert.deepEqual([customTypes(f), readFileSync(f.chronicle.path, 'utf8')], [[FOCUS_TYPE], '{']);
});

test('the dialog shows the four rows in each tab: here, effective and the scope that decides', async t => {
  const f = adapterFixture(t); withDestination(f);
  const controller = f.make();
  controller.selectScope('project'); select(controller, 'upload'); controller.toggleSelected();
  await run(controller.beginApply());
  const keys = { matches: () => false };
  const panel = new ScopedSettingsPanel({ title: 'Historian settings', controller, theme: PLAIN_THEME, keys, requestRender() {}, runAction() {}, cancel() {} });
  const FOCUS_ROW = '   ✎  Journal focus      inherit  Significant research, experiments,';
  // The focus is longer than the pane is wide: its row is compared up to where the pane cuts it.
  const rows = scope => {
    controller.selectScope(scope); panel.invalidate();
    return panel.render(100).slice(1, 6).map(line => line.startsWith(FOCUS_ROW) ? FOCUS_ROW : line.trimEnd());
  };
  const above = [
    '      SETTING            HERE     EFFECTIVE',
    '  [ ] Historian capture  inherit  off · default',
    '   ✎  Worker model       inherit  fixture-a/managed (off) · managed',
    FOCUS_ROW,
  ];
  assert.deepEqual(rows('session'), [...above, '▌ [x] Chronicle upload   inherit  on · project']);
  assert.deepEqual(rows('project'), [...above, '▌ [x] Chronicle upload   on       on · project']);
  assert.deepEqual(rows('global'), [...above, '▌ [ ] Chronicle upload   inherit  on · project']);
  const footer = panel.render(100).join('\n');
  assert.match(footer, /A project setting overrides this scope \(off here\)\./);
  assert.match(footer, /↑↓ select {2}tab scope {2}space toggle {2}esc close$/);
  controller.selectScope('project'); panel.invalidate();
  assert.match(panel.render(100).join('\n'), /↑↓ select {2}tab scope {2}space toggle {2}r inherit {2}esc close$/);

  // Where the selected row's value of the tab is stored: the upload row's global value is not in the file of the capture settings.
  const storage = (scope, id) => {
    controller.selectScope(scope); select(controller, id); panel.invalidate();
    return panel.render(400).filter(line => line.startsWith('Saved to ') || line.startsWith('Applies to '));
  };
  const projectLine = `Saved to ${JSON.stringify([f.ctx.cwd, f.projectTarget])}`;
  assert.deepEqual(['enabled', 'model', 'focus', 'upload'].map(id => storage('global', id)),
    [...['enabled', 'model', 'focus'].map(() => [`Saved to ${f.preferences.path}`]), [`Saved to ${f.chronicle.path}`]]);
  for (const id of ['enabled', 'upload']) assert.deepEqual([storage('session', id), storage('project', id)], [['Applies to this session only.'], [projectLine]]);
});

test('review 2: a project ON whose file cannot be written stores no fingerprint', async t => {
  const f = adapterFixture(t); withDestination(f);
  const controller = f.make();
  f.state.token = () => { throw new Error('Synthetic project write failure'); };
  controller.selectScope('project'); select(controller, 'upload'); controller.toggleSelected();
  await run(controller.beginApply());
  assert.match(controller.state().notice, /^Apply did not complete: Error: Synthetic project write failure\./);
  assert.deepEqual([storedUpload(f).tokenHash, existsSync(f.projectTarget), controller.pending('project').length], [null, false, 1]);
});

test('review 4: the upload switch is written to the project location confirmed at the start of its Apply, never to one resolved anew', async t => {
  const f = adapterFixture(t); withDestination(f);
  const confirmed = f.ctx.cwd, retargeted = join(f.directory, 'retargeted'), link = join(f.directory, 'link');
  mkdirSync(retargeted); symlinkSync(confirmed, link); f.ctx.cwd = link;
  const controller = f.make();
  controller.selectScope('project'); select(controller, 'upload'); controller.toggleSelected();
  // The Apply asks for the project's trust each time it resolves the project location. The first question is the
  // resolution that is confirmed and locked; the link is retargeted at the second, before that one resolves.
  f.state.beforeApply = () => {
    let questions = 0;
    f.ctx.isProjectTrusted = () => { if (++questions === 2) { rmSync(link); symlinkSync(retargeted, link); } return true; };
  };
  await run(controller.beginApply());
  assert.match(controller.state().notice, /^Apply did not complete: Error: Historian project trust or settings target changed before write\./);
  assert.deepEqual([existsSync(join(retargeted, '.pi', 'historian.json')), existsSync(f.projectTarget), storedUpload(f).tokenHash], [false, false, null]);
});

test('review 6, global tab: the capture file is written first; when the upload file then cannot be written, the capture setting stays saved and the dialog says so', async t => {
  const f = adapterFixture(t); withDestination(f);
  const controller = f.make(), before = readFileSync(f.chronicle.path, 'utf8');
  controller.selectScope('global'); select(controller, 'upload'); controller.toggleSelected();
  await edit(controller, f.dialogs, 'focus', 'Saved before the upload file');
  onceBetweenWrites(f, () => existsSync(f.preferences.path), () => chmodSync(f.agentDir, NO_NEW_FILES));
  try { await run(controller.beginApply()); } finally { chmodSync(f.agentDir, PRIVATE_DIRECTORY); }
  assert.match(controller.state().notice, /^Apply did not complete: Error: The other settings of this Apply were saved; Chronicle upload was not: EACCES/);
  assert.deepEqual([f.preferences.readOverrides(), readFileSync(f.chronicle.path, 'utf8'), controller.pending('global').length, f.applied.length],
    [{ focus: 'Saved before the upload file' }, before, 2, 0]);
  assert.deepEqual(uploadCells(controller, 'global'), { checked: true, localText: 'on', effectiveText: 'on', origin: 'global', inactive: '', staged: true }, 'the switch is still only staged');
});

test('review 6, global tab: a capture setting that is refused leaves the upload file as it was', async t => {
  const f = adapterFixture(t); withDestination(f); withoutModel(f);
  const controller = f.make(), before = readFileSync(f.chronicle.path, 'utf8');
  controller.selectScope('global'); select(controller, 'upload'); controller.toggleSelected();
  select(controller, 'enabled'); controller.toggleSelected();
  await run(controller.beginApply());
  assert.match(controller.state().notice, /^Apply did not complete: Error: Configure a Historian model before enabling\./);
  assert.deepEqual([readFileSync(f.chronicle.path, 'utf8'), existsSync(f.preferences.path)], [before, false]);
});

test('review 6, project tab: the project file is written first, with the capture setting and the switch; when the fingerprint then cannot be stored, both stay saved and the dialog says so', async t => {
  const f = adapterFixture(t); withDestination(f);
  const controller = f.make(), before = readFileSync(f.chronicle.path, 'utf8');
  controller.selectScope('project'); select(controller, 'upload'); controller.toggleSelected();
  await edit(controller, f.dialogs, 'focus', 'Saved before the fingerprint');
  onceBetweenWrites(f, () => existsSync(f.projectTarget), () => chmodSync(f.agentDir, NO_NEW_FILES));
  try { await run(controller.beginApply()); } finally { chmodSync(f.agentDir, PRIVATE_DIRECTORY); }
  assert.match(controller.state().notice,
    /^Apply did not complete: Error: The settings of this Apply were saved; the fingerprint of the token was not stored, switch Chronicle upload on again to store it: EACCES/);
  const project = JSON.parse(readFileSync(f.projectTarget, 'utf8'));
  assert.deepEqual([project.focus, project.upload, readFileSync(f.chronicle.path, 'utf8'), f.applied.length], ['Saved before the fingerprint', true, before, 0]);
  assert.deepEqual(uploadCells(controller, 'project'), { checked: true, localText: 'on', effectiveText: 'on', origin: 'project', inactive: '', staged: true });
});

test('review 6, project tab: a capture setting that is refused leaves the project file unwritten and the upload file as it was', async t => {
  const f = adapterFixture(t); withDestination(f); withoutModel(f);
  const controller = f.make(), before = readFileSync(f.chronicle.path, 'utf8');
  controller.selectScope('project'); select(controller, 'upload'); controller.toggleSelected();
  select(controller, 'enabled'); controller.toggleSelected();
  await run(controller.beginApply());
  assert.match(controller.state().notice, /^Apply did not complete: Error: Configure a Historian model before requesting project ON\./);
  assert.deepEqual([readFileSync(f.chronicle.path, 'utf8'), existsSync(f.projectTarget)], [before, false]);
});

async function extensionFixture(t) {
  const directory = mkdtempSync(join(tmpdir(), 'historian-command-ui-'));
  const agentDir = join(directory, 'agent');
  const cwd = join(directory, 'project');
  mkdirSync(agentDir);
  mkdirSync(cwd);

  const previous = process.env.PI_CODING_AGENT_DIR;
  process.env.PI_CODING_AGENT_DIR = agentDir;
  const manager = SessionManager.inMemory();
  const handlers = new Map();
  const commands = new Map();
  const startUI = uiFixture();
  const commandUI = uiFixture();
  const ctxA = {
    cwd, mode: 'tui', hasUI: true,
    isProjectTrusted: () => true,
    sessionManager: manager,
    modelRegistry: {
      find: () => undefined,
      getAvailable: () => [],
    },
    ui: startUI.ui,
  };
  // Commands get a fresh context object, not the session_start object.
  const ctxB = { ...ctxA, ui: commandUI.ui };
  const preferences = new PreferenceStore(
    join(agentDir, 'historian.json'),
  );

  let appendHook = () => {};
  registerHistorian({
    on(name, handler) { handlers.set(name, handler); },
    registerCommand(name, command) { commands.set(name, command); },
    registerTool() {},
    appendEntry(type, data) { manager.appendCustomEntry(type, data); appendHook(type, data); },
    events: { emit() {}, on: () => () => {} },
  });

  t.after(async () => {
    try {
      await handlers.get('session_shutdown')(
        { type: 'session_shutdown', reason: 'quit' }, ctxA,
      );
    } finally {
      if (previous === undefined) {
        delete process.env.PI_CODING_AGENT_DIR;
      } else {
        process.env.PI_CODING_AGENT_DIR = previous;
      }
      rmSync(directory, { recursive: true, force: true });
    }
  });

  await handlers.get('session_start')(
    { type: 'session_start' }, ctxA,
  );
  return {
    ctxA, ctxB, manager, preferences, startUI, commandUI, handlers,
    setAppendHook(value) { appendHook = value; },
    command: commands.get('historian'),
  };
}

test('real extension factory: the dialog switches capture on at Apply, without a confirmation or a record beside the setting', {
  timeout: 15000,
}, async t => {
  const f = await extensionFixture(t);
  f.preferences.update(() => ({ model: managedModel }));
  const showing = f.command.handler('settings', f.ctxB);
  const errors = () => f.commandUI.notices.some(notice => notice.level === 'error');
  await eventually(() => f.commandUI.panels.length >= 1 || errors());
  assert.equal(f.commandUI.panels.length, 1, JSON.stringify(f.commandUI.notices));
  f.commandUI.panels[0].component.handleInput(' ');
  f.commandUI.panels[0].component.handleInput('\x13');
  await eventually(() => f.commandUI.panels.length >= 2 || errors());
  assert.equal(f.commandUI.panels.length, 2, JSON.stringify(f.commandUI.notices));
  assert.equal(errors(), false);
  assert.equal(f.commandUI.confirmations.length, 0);
  assert.equal(f.commandUI.inputs.length, 0);
  assert.deepEqual(f.manager.getEntries().filter(entry => entry.type === 'custom').map(entry => [entry.customType, entry.data.enabled]), [[ENABLED_TYPE, true]]);
  await f.command.handler('', { ...f.ctxB, mode: 'rpc' });
  assert.match(f.commandUI.notices.at(-1).message, /^Historian ON \(session\)\n/);
  assert.match(f.commandUI.notices.at(-1).message, /\nError: none\n/);
  f.commandUI.panels[1].component.handleInput('\x1b');
  await showing;
});

test('real extension factory: a session shutdown from the callback of the model record ends the Apply before it appends enablement', {
  timeout: 15000,
}, async t => {
  const f = await extensionFixture(t); let shutdown;
  f.setAppendHook(type => {
    if (type === MODEL_TYPE) shutdown = f.handlers.get('session_shutdown')({ type: 'session_shutdown', reason: 'quit' }, f.ctxA);
  });
  const records = () => f.manager.getEntries().filter(entry => entry.type === 'custom').map(entry => entry.customType);
  f.commandUI.inputValues.push('fixture-b candidate high');
  const showing = f.command.handler('settings', f.ctxB);
  await eventually(() => f.commandUI.panels.length >= 1);
  const first = f.commandUI.panels[0].component;
  first.handleInput(' ');
  first.handleInput('\x1b[B');
  first.handleInput('\r');
  await eventually(() => f.commandUI.panels.length >= 2);
  assert.deepEqual(records(), [], 'the switch and the model are staged only');
  f.commandUI.panels[1].component.handleInput('\x13');
  await eventually(() => shutdown !== undefined);
  await shutdown; await showing;
  assert.deepEqual(records(), [MODEL_TYPE]);
});

test('real extension factory: bare status and functional fresh-context settings', {
  timeout: 15000,
}, async t => {
  const f = await extensionFixture(t);
  assert.notEqual(f.ctxA, f.ctxB);
  assert.equal(f.ctxA.cwd, f.ctxB.cwd);
  assert.equal(
    f.ctxA.sessionManager.getSessionId(),
    f.ctxB.sessionManager.getSessionId(),
  );

  await f.command.handler('', { ...f.ctxB, mode: 'rpc' });
  assert.match(f.commandUI.notices.at(-1).message, /^Historian OFF/);
  assert.equal(f.commandUI.panels.length, 0);
  assert.equal(existsSync(f.preferences.path), false);
  assert.equal(
    f.manager.getEntries().filter(entry => entry.type === 'custom').length,
    0,
  );

  f.commandUI.inputValues.push('Fresh command-context focus');
  const showing = f.command.handler('settings', f.ctxB);
  const errors = () => f.commandUI.notices.some(
    notice => notice.level === 'error',
  );

  await eventually(() => f.commandUI.panels.length >= 1 || errors());
  assert.equal(
    f.commandUI.panels.length, 1,
    JSON.stringify(f.commandUI.notices),
  );
  assert.equal(f.startUI.panels.length, 0);

  const first = f.commandUI.panels[0].component;
  assert.match(first.render(100).join('\n'), /Historian settings/);
  first.handleInput('\x1b[B');
  first.handleInput('\x1b[B');
  first.handleInput('\r');

  await eventually(() => f.commandUI.panels.length >= 2 || errors());
  assert.equal(
    f.commandUI.panels.length, 2,
    JSON.stringify(f.commandUI.notices),
  );
  assert.equal(f.commandUI.inputs.length, 1);
  assert.equal(f.startUI.inputs.length, 0);
  assert.equal(
    f.manager.getEntries().some(entry => entry.customType === FOCUS_TYPE),
    false,
    'Editing must only stage the focus',
  );

  f.commandUI.panels[1].component.handleInput('\x13');
  await eventually(() => f.commandUI.panels.length >= 3 || errors());
  assert.equal(
    f.commandUI.panels.length, 3,
    JSON.stringify(f.commandUI.notices),
  );

  const focus = f.manager.getEntries().filter(
    entry => entry.type === 'custom' && entry.customType === FOCUS_TYPE,
  );
  assert.equal(focus.length, 1);
  assert.equal(focus[0].data.focus, 'Fresh command-context focus');
  assert.deepEqual(
    f.manager.getEntries().filter(entry => entry.type === 'custom').map(entry => entry.customType),
    [FOCUS_TYPE],
  );
  assert.equal(f.commandUI.confirmations.length, 0);
  assert.equal(errors(), false);

  f.commandUI.panels[2].component.handleInput('\x1b');
  await showing;

  // Initial read failure must notify instead of mounting an unusable pane.
  writeFileSync(f.preferences.path, '{');
  const openings = f.commandUI.panels.length;
  await f.command.handler('settings', { ...f.ctxB });
  assert.equal(f.commandUI.panels.length, openings);
  assert.ok(f.commandUI.notices.some(
    notice => notice.level === 'error' &&
      /Invalid Historian defaults/.test(notice.message),
  ));
  assert.equal(readFileSync(f.preferences.path, 'utf8'), '{');
});

import test from 'node:test';
import assert from 'node:assert/strict';
import { stripTerminalSequences, visibleWidth } from '@earendil-works/pi-tui';
import { renderLayoutFrame } from '@earendil-works/pi-tui/dist/layout.js';
import { CuckooView } from '../src/view.ts';
import { projectContent, projectTitle } from '../src/presentation.ts';
import { checkpoint } from '../src/report.ts';
import { EMPTY_SET } from '../src/current.ts';
import { eventBus } from './fixtures/event-bus.mjs';

const enter = '\r', escape = '\x1b', down = '\x1b[B', up = '\x1b[A', tab = '\t';
const keys = { matches: (key, action) => (key === escape && action === 'tui.select.cancel') || (key === enter && action === 'tui.select.confirm') };
const theme = { fg: (_, text) => text, bg: (_, text) => text, bold: text => text };
const channel = 'ponygirls-cuckoo:project:v1';
const decisions = { heading: 'Decisions\x1b[2J', lines: ['D-17 DECISION Choose\t排程\n\x07' + '界'.repeat(20)] };
const tasks = { heading: 'Tasks', lines: Array.from({ length: 40 }, (_, n) => 'T-' + (n + 10) + ' IN-PROGRESS Ship ' + n) };
const snapshot = {
  label: 'ext\x1b[2J', title: 'Board · atlas\n\x1b[2J', summary: 'atlas\n\x1b[2J', counts: '40 tasks · 1 decision\x07',
  stale: true, sections: [decisions, tasks],
};

const reports = ['early', 'recent'].map(id => checkpoint(id, JSON.stringify({
  objectives: ['First', 'Second'].map(objective => ({ objective, progress: 'Here', issues: [], eta: 'Later' })), rules: [],
})));
const current = { ...EMPTY_SET, events: 1 };

function open(allocated, initial, checkpoints, set, mode, palette) {
  let panel, frames = 0, value = initial, listener;
  const saved = [], notices = [], terminal = { rows: 30 };
  const ctx = {
    cwd: '/fixture', sessionManager: { getSessionId: () => 'session' }, hasUI: true, mode,
    ui: {
      notify: (message, level) => notices.push({ message, level }), setWidget() {},
      custom: factory => new Promise(resolve => {
        panel = factory({ terminal, requestRender: () => { frames++; } }, palette, keys, resolve);
      }),
    },
  };
  const comments = { saved: () => [], save: (_, drafts) => saved.push(...drafts) };
  const events = eventBus();
  events.on(channel, request => {
    assert.equal(request.sessionId, 'session');
    assert.equal(request.cwd, ctx.cwd);
    request.accept({
      read() {
        if (value instanceof Error) throw value;
        return value;
      },
      subscribe(changed) {
        assert.equal(listener, undefined);
        listener = changed;
        return () => { listener = undefined; };
      },
    });
  });
  const view = new CuckooView(() => assert.fail('unexpected inquiry'), comments, Date.now, events);
  const intro = ['Cuckoo: ON', ...Array(8).fill('Configuration: ' + 'long '.repeat(12))].join('\n');
  const done = view.showReports(ctx, checkpoints, intro, set);
  return {
    saved, notices,
    async shutdown() {
      view.dispose(ctx);
      assert.equal(listener, undefined);
      await done;
    },
    change(next) {
      const before = frames;
      value = next;
      assert.ok(listener);
      listener();
      assert.ok(frames > before);
    },
    draw(width, height) {
      terminal.rows = height;
      if (!allocated) return panel.render(width).join('\n');
      for (let attempt = 0; attempt < 12; attempt++) {
        const before = frames;
        const frame = renderLayoutFrame(panel, width, height, () => { frames++; });
        if (before === frames) return frame.lines.map(line => line.trimEnd()).join('\n');
      }
      assert.fail('panel did not settle');
    },
    press(...inputs) { for (const input of inputs) panel.handleInput(input); },
    async close() {
      if (mode === 'tui') {
        panel.handleInput(escape);
        assert.equal(listener, undefined, 'Escape closes the panel and releases the source');
        assert.deepEqual(notices, []);
      }
      await done;
      assert.equal(listener, undefined);
      view.dispose(ctx);
    },
  };
}

test('plain reports include the project between the current set and saved reports', async () => {
  const plain = open(false, snapshot, reports, current, 'rpc', theme);
  await plain.close();
  assert.equal(plain.notices.length, 1);
  assert.match(plain.notices[0].message, /Current set.*atlas.*stale.*D-17 DECISION.*T-10 IN-PROGRESS.*recent.*early/s);
  assert.doesNotMatch(plain.notices[0].message, /[\x07\x1b\t]|\[2J/);
});

test('selection stays bold on its background across an ellipsis and the remaining cells', async () => {
  const palette = {
    fg: (_, text) => '\x1b[36m' + text + '\x1b[39m',
    bg: (token, text) => (token === 'selectedBg' ? '\x1b[44m' : '\x1b[45m') + text + '\x1b[49m',
    bold: text => '\x1b[1m' + text + '\x1b[22m',
  };
  const panel = open(false, { ...snapshot, summary: 'atlas-long-project' }, reports, EMPTY_SET, 'tui', palette);
  const lines = panel.draw(34, 16).split('\n');
  const header = lines.find(line => line.includes('Status'));
  const status = header.slice(0, header.indexOf('Status'));
  assert.ok(status.lastIndexOf('\x1b[36m') > status.lastIndexOf('\x1b[0m'), header);
  const row = lines.find(line => line.includes('▌'));
  assert.equal(visibleWidth(row), 34);
  let background = false, bold = false;
  for (const [, code, text] of row.matchAll(/\x1b\[(\d+)m|([^\x1b]+)/g)) {
    if (code === '44') background = true;
    if (code === '1') bold = true;
    if (code === '49' || code === '0') background = false;
    if (code === '22' || code === '0') bold = false;
    if (text) {
      assert.ok(background, 'selection background missing at ' + text);
      if (text.replace('▌', '').trim()) assert.ok(bold, 'selection weight missing at ' + text);
    }
  }
  assert.match(stripTerminalSequences(row), /atlas-l… │ +· │ stale/);
  await panel.close();
});

for (const allocated of [false, true]) {
  test('34 columns show project identity and status together, allocated height ' + allocated, async () => {
    const board = { ...snapshot, summary: 'release', title: 'Board · release' };
    const panel = open(allocated, board, reports, EMPTY_SET, 'tui', theme);
    const narrow = panel.draw(34, 16);
    assert.match(narrow, /▌ ext │ release +│ +· │ stale/);
    assert.match(narrow, /Board · release · stale/);
    for (const line of panel.draw(24, 16).split('\n')) assert.ok(visibleWidth(line) <= 24, line);
    panel.change({ ...board, stale: false });
    assert.match(panel.draw(34, 16), /▌ ext │ release +│ +· │ project/);
    panel.press(down);
    assert.match(panel.draw(34, 16), /▌ +2 │ recent +│ +2 │ saved/);
    await panel.close();
  });

  test('project in an empty panel, allocated height ' + allocated, async () => {
    const empty = open(allocated, undefined, [], EMPTY_SET, 'tui', theme);
    const before = empty.draw(100, 30);
    assert.match(before, /No Cuckoo reports/);
    empty.change(snapshot);
    const visible = empty.draw(100, 30);
    assert.doesNotMatch(visible, /Request ID/);
    assert.match(visible, /atlas.*stale.*Decisions.*D-17 DECISION.*Tasks.*T-10 IN-PROGRESS/s);
    assert.match(empty.draw(60, 14), /D-17 DECISION/);
    empty.press(...Array(39).fill(down));
    assert.match(empty.draw(60, 14), /T-49 IN-PROGRESS Ship 39/);
    empty.change({ ...snapshot, sections: [] });
    assert.equal(empty.draw(100, 30), before);
    empty.draw(60, 14);
    empty.press('\x1b[F');
    const bottom = empty.draw(60, 14);
    empty.change(undefined);
    assert.equal(empty.draw(60, 14), bottom);
    await empty.close();
  });

  test('live project, read-only detail and checkpoint draft, allocated height ' + allocated, async () => {
    const panel = open(allocated, snapshot, reports, current, 'tui', theme);
    const table = panel.draw(100, 30);
    assert.match(table, /▌ *now.*\n +ext.*atlas.*\n +2 .*recent/);
    panel.press(down);
    assert.match(panel.draw(100, 30), /▌ *ext.*40 tasks · 1 decision/);
    panel.change({ ...snapshot, stale: false, summary: 'atlas' });
    const fresh = panel.draw(100, 30);
    assert.doesNotMatch(fresh, /stale/);
    assert.match(fresh, /▌ *ext.*atlas.*project/);
    assert.doesNotMatch(fresh, /\[2J|[\x07\t]/);
    panel.change(snapshot);
    const narrow = panel.draw(34, 16);
    assert.match(narrow, /▌ *ext.*stale/);
    assert.doesNotMatch(narrow, /· 4/);
    panel.press(tab);
    assert.doesNotMatch(panel.draw(100, 30), /This checkpoint/);
    panel.press(enter, 'c', 'x');
    for (const [width, height] of [[100, 30], [60, 14], [34, 16], [24, 8]]) {
      const body = panel.draw(width, height).replaceAll('\x1b[0m', '');
      assert.doesNotMatch(body, /Request ID|comment|[\x07\x1b\t]/i);
      assert.match(body, /^Decisions$/m, 'Cuckoo can run without the Inbox integration');
      const decision = body.split('\n').find(line => line.includes('D-17 DECISION'));
      assert.ok(decision && visibleWidth(decision) <= width, body);
      if (width <= 34) assert.match(decision, /…$/);
    }
    panel.draw(60, 14);
    panel.press(down, down);
    assert.doesNotMatch(panel.draw(60, 14), /D-17 DECISION/);
    panel.press(up);
    assert.match(panel.draw(60, 14), /D-17 DECISION/);
    panel.press(escape);
    assert.match(panel.draw(100, 30), /▌ *ext/);
    panel.change({ ...snapshot, sections: [{ ...decisions, lines: [] }, { ...tasks, lines: [tasks.lines[0]] }] });
    assert.doesNotMatch(panel.draw(60, 14), /D-17 DECISION|Decisions/);
    panel.change(snapshot);
    panel.press(down);
    panel.draw(100, 30);
    panel.press(enter);
    panel.draw(100, 30);
    panel.press(down, 'c', ...'draft');
    assert.match(panel.draw(100, 30), /Comment on Objective 2/);
    panel.change(undefined);
    assert.match(panel.draw(100, 30), /checkpoint 2 of 2.*Comment on Objective 2.*draft/s);
    panel.change(snapshot);
    panel.press(enter, escape);
    assert.match(panel.draw(100, 30), /▌ *2 .*recent/);
    panel.press(up, 'x', 'c');
    assert.doesNotMatch(panel.draw(100, 30), /Comment on|remove new comment|c comment/);
    panel.press(enter);
    panel.change(undefined);
    assert.match(panel.draw(100, 30), /▌ *now/);
    await panel.close();
    assert.equal(panel.saved.length, 1);
    assert.deepEqual(panel.saved[0].target, { kind: 'objective', index: 1 });
    assert.equal(panel.saved[0].requestId, 'recent');
    assert.equal(panel.saved[0].text, 'draft');
  });

  test('a late project keeps the draft and a disappearing project restores the list, allocated height ' + allocated, async () => {
    const delayed = open(allocated, undefined, reports, EMPTY_SET, 'tui', theme);
    delayed.press(down, tab, 'c', ...'keep');
    delayed.change(snapshot);
    assert.match(delayed.draw(100, 30), /checkpoint 1 of 2.*keep/s);
    delayed.press(enter);
    await delayed.close();
    assert.equal(delayed.saved[0].requestId, 'early');

    const first = open(allocated, snapshot, reports, EMPTY_SET, 'tui', theme);
    assert.match(first.draw(140, 40), /▌ *ext.*recent.*early/s);
    first.press(enter);
    first.change(undefined);
    assert.match(first.draw(140, 40), /▌ *2 .*recent/);
    await first.close();
  });
}

test('shutdown releases the project and saves an unfinished native draft', async () => {
  const panel = open(false, snapshot, reports, EMPTY_SET, 'tui', theme);
  panel.press(down, tab, 'c', ...'unfinished');
  await panel.shutdown();
  assert.equal(panel.saved.length, 1);
  assert.equal(panel.saved[0].requestId, 'recent');
  assert.equal(panel.saved[0].text, 'unfinished');
});

test('a failed project refresh reports the error and leaves the checkpoint draft editable', async () => {
  const panel = open(false, snapshot, reports, EMPTY_SET, 'tui', theme);
  panel.press(down, tab, 'c', ...'keep');
  panel.change(new Error('project unavailable'));
  assert.equal(panel.notices.shift().level, 'error');
  assert.match(panel.draw(100, 30), /checkpoint 2 of 2.*keep/s);
  panel.change(snapshot);
  panel.press(enter);
  await panel.close();
  assert.equal(panel.saved[0].requestId, 'recent');
  assert.equal(panel.saved[0].text, 'keep');
});

test('history ignores providers and ambiguous replies leave the native report intact', async () => {
  const events = eventBus(), notices = [];
  const ctx = { cwd: '/fixture', sessionManager: { getSessionId: () => 'session' }, mode: 'rpc',
    ui: { notify: (message, level) => notices.push({ message, level }) } };
  const view = new CuckooView(assert.fail, { saved: () => [], save: assert.fail }, Date.now, events);
  await view.showReports(ctx, reports, '', current);
  const native = notices.pop();
  assert.match(native.message, /recent.*early/s);
  let requests = 0;
  for (let i = 0; i < 2; i++) events.on(channel, request => {
    requests++;
    request.accept({ read: assert.fail, subscribe: assert.fail });
  });
  await view.showHistory(ctx, [], []);
  assert.equal(requests, 0);
  notices.length = 0;
  await view.showReports(ctx, reports, '', current);
  assert.equal(requests, 2);
  assert.equal(notices[0].level, 'warning');
  assert.deepEqual(notices[1], native);
});

test('a failed subscription leaves the report usable', async () => {
  const events = eventBus(), notices = [];
  events.on(channel, request => request.accept({
    read: () => snapshot, subscribe() { throw new Error('subscription unavailable'); },
  }));
  let panel;
  const ctx = { cwd: '/fixture', sessionManager: { getSessionId: () => 'session' }, mode: 'tui', hasUI: true,
    ui: { notify: (message, level) => notices.push({ message, level }),
      custom: factory => new Promise(done => { panel = factory({ terminal: { rows: 30 }, requestRender() {} }, theme, keys, done); }) } };
  const view = new CuckooView(assert.fail, { saved: () => [], save: assert.fail }, Date.now, events);
  const done = view.showReports(ctx, reports, '', current);
  assert.equal(notices[0]?.level, 'error');
  assert.match(panel.render(100).join('\n'), /recent/);
  panel.handleInput(escape);
  await done;
});

test('a throwing discovery listener leaves native reports usable in plain and TUI modes', async () => {
  const events = eventBus(), notices = [];
  events.on(channel, () => { throw new Error('discovery boom'); });
  const rpcCtx = { cwd: '/fixture', sessionManager: { getSessionId: () => 'session' }, mode: 'rpc',
    ui: { notify: (message, level) => notices.push({ message, level }) } };
  const view = new CuckooView(assert.fail, { saved: () => [], save: assert.fail }, Date.now, events);
  await view.showReports(rpcCtx, reports, '', current);
  assert.equal(notices[0]?.level, 'error');
  assert.match(notices[1]?.message ?? '', /recent.*early/s);

  notices.length = 0;
  let panel;
  const tuiCtx = { cwd: '/fixture', sessionManager: { getSessionId: () => 'session' }, mode: 'tui', hasUI: true,
    ui: { notify: (message, level) => notices.push({ message, level }),
      custom: factory => new Promise(done => { panel = factory({ terminal: { rows: 30 }, requestRender() {} }, theme, keys, done); }) } };
  const done = view.showReports(tuiCtx, reports, '', current);
  assert.equal(notices[0]?.level, 'error');
  assert.match(panel.render(100).join('\n'), /recent/);
  panel.handleInput(escape);
  await done;
});

test('post-dispose project notifications are ignored and narrow stale titles stay within width', async () => {
  const events = eventBus(), notices = [];
  let changed, reads = 0, renders = 0, panel;
  events.on(channel, request => request.accept({
    read() { reads++; return snapshot; },
    subscribe(cb) { changed = cb; return () => {}; },
  }));
  const ctx = { cwd: '/fixture', sessionManager: { getSessionId: () => 'session' }, mode: 'tui', hasUI: true,
    ui: { notify: (message, level) => notices.push({ message, level }),
      custom: factory => new Promise(done => { panel = factory({ terminal: { rows: 20 }, requestRender() { renders++; } }, theme, keys, done); }) } };
  const view = new CuckooView(assert.fail, { saved: () => [], save: assert.fail }, Date.now, events);
  const done = view.showReports(ctx, [], '', EMPTY_SET);
  const cleaned = projectContent(snapshot);
  for (const width of [4, 6, 8, 12]) {
    const title = projectTitle(theme, width, cleaned);
    assert.ok(visibleWidth(title) <= width, `title width ${width}: ${title}`);
    assert.ok(panel.render(width).includes(title), `panel width ${width} missing ${title}`);
  }
  panel.handleInput(escape);
  await done;
  const readsAfterClose = reads, rendersAfterClose = renders;
  changed();
  assert.equal(reads, readsAfterClose);
  assert.equal(renders, rendersAfterClose);
  assert.deepEqual(notices, []);
});

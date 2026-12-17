// Rules of the view model (src/view-model.ts), on inputs of the test's own. Runs on the compiled modules in .cache/test.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import * as vm from '../.cache/test/web/src/view-model.js';

const item = (id, over = {}) => ({ key: `p/${id}`, project: 'p', projectName: 'alpha', host: 'h1', id, kind: 'q', status: 'pending', session: 's1', rev: 1, title: id, created: 0, updated: 0, ...over });
const session = (key, over = {}) => ({ key, id: 's1', host: 'h1', name: key, project: 'p', projectName: 'alpha', busy: false, busySince: null, inbox: true, prompts: true, ...over });
const live = (sessions, items = []) => ({ connection: 'live', sessions, items, loading: false, error: null });

test('pending holds what waits for the person; the rest is only under All', () => {
  const items = ['pending', 'blocked', 'asked', 'unread', 'answered', 'done', 'dismissed', 'viewed'].map((status, index) => item(`I${index}`, { status }));
  assert.deepEqual(vm.inboxOrder(items, 'pending').map((entry) => entry.status), ['pending', 'blocked', 'asked', 'unread']);
  assert.equal(vm.inboxOrder(items, 'all').length, 8);
  assert.equal(vm.pendingCount(items), 4);
});

test('pending lists the longest waiting first, All the newest change first, each within its project', () => {
  const items = [item('B', { created: 30, updated: 90 }), item('A', { created: 10, updated: 50 }), item('Z', { project: 'q', projectName: 'beta', created: 1, updated: 99 })];
  assert.deepEqual(vm.inboxOrder(items, 'pending').map((entry) => entry.id), ['A', 'B', 'Z']);
  assert.deepEqual(vm.inboxOrder(items, 'all').map((entry) => entry.id), ['B', 'A', 'Z']);
});

test('the same project name on two hosts is two groups', () => {
  const groups = vm.inboxGroups([item('A'), item('B', { project: 'p2', host: 'h2' })], 'pending');
  assert.deepEqual(groups.map((group) => [group.projectName, group.host]), [['alpha', 'h1'], ['alpha', 'h2']]);
});

test('the next waiting item follows in list order, wraps, and is null when nothing else waits', () => {
  const items = [item('A', { created: 1 }), item('B', { created: 2 }), item('C', { created: 3, status: 'answered' })];
  assert.equal(vm.nextPending(items, 'p/A'), 'p/B');
  assert.equal(vm.nextPending(items, 'p/B'), 'p/A');
  assert.equal(vm.nextPending([item('A')], 'p/A'), null);
});

test('nothing can be sent for a project without a live inbox bridge, or while not live', () => {
  assert.equal(vm.gateOf(live([session('r1')]), 'p'), null);
  assert.equal(vm.gateOf(live([session('r1', { inbox: false })]), 'p'), 'gone');
  assert.equal(vm.gateOf(live([session('r1', { project: 'other' })]), 'p'), 'gone');
  assert.equal(vm.gateOf({ ...live([session('r1')]), connection: 'lost' }, 'p'), 'stale');
});

test('what can be written depends on kind and status', () => {
  assert.deepEqual(vm.modesOf(item('Q')), ['answer', 'followup']);
  assert.deepEqual(vm.modesOf(item('Q', { status: 'blocked' })), ['answer', 'followup']);
  assert.deepEqual(vm.modesOf(item('O', { kind: 'oa' })), ['done', 'followup']);
  assert.deepEqual(vm.modesOf(item('Q', { status: 'answered' })), ['followup']);
  assert.deepEqual(vm.modesOf(item('A', { kind: 'a', status: 'unread' })), ['followup']);
  assert.equal(vm.needsText('answer') && vm.needsText('followup'), true);
  assert.equal(vm.needsText('done') || vm.needsText('dismiss') || vm.needsText('viewed'), false);
});

test('an item names its session only while that session is connected in the same project', () => {
  const sessions = [session('r1'), session('r2', { id: 's1', project: 'other' })];
  assert.equal(vm.sessionOf(sessions, item('A'))?.key, 'r1');
  assert.equal(vm.sessionOf(sessions, item('A', { session: 'gone' })), null);
  assert.deepEqual(vm.waitingOf([item('A'), item('B', { status: 'done' }), item('C', { session: 's2' })], sessions[0]).map((entry) => entry.id), ['A']);
});

test('hosts come from the roster, with the inboxes their sessions share', () => {
  const rows = vm.hostRows([session('r1'), session('r2', { inbox: false, projectName: 'beta' }), session('r3', { host: 'h2', projectName: 'gamma' })]);
  assert.deepEqual(rows.map((row) => [row.host, row.sessions.length, row.shared]), [['h1', 2, ['alpha']], ['h2', 1, ['gamma']]]);
});

test('a session without a name is shown by the tail of its id, which is where time-based ids differ', () => {
  const first = session('r1', { name: '', id: '019b2f40-7c1e-7aa2-9d3e-5f6a7b8c9d01' }), second = { ...first, id: '019b2f40-7c1e-7aa2-9d3e-5f6a7b8c9d02' };
  assert.equal(vm.sessionName(first), 'Session …7b8c9d01');
  assert.notEqual(vm.sessionName(first), vm.sessionName(second));
  assert.equal(vm.sessionName(session('r1', { name: 'docs' })), 'docs');
  assert.equal(vm.shortId('s1'), 's1');
});

test('reading an item after an unconfirmed send tells a change from none by revision or status', () => {
  const before = item('A', { rev: 3 });
  assert.equal(vm.afterUncertain(before, { ...before, rev: 4 }), 'changed');
  assert.equal(vm.afterUncertain(before, { ...before, status: 'answered' }), 'changed');
  assert.equal(vm.afterUncertain(before, { ...before }), 'unchanged');
});

test('times: relative ages, running durations, UTC clock', () => {
  const now = Date.UTC(2026, 0, 15, 14, 2, 11);
  assert.equal(vm.ago(now - 30_000, now), 'now');
  assert.equal(vm.ago(now - 12 * 60_000, now), '12m');
  assert.equal(vm.ago(now - 125 * 60_000, now), '2h 5m');
  assert.equal(vm.ago(now - 49 * 3_600_000, now), '2d');
  assert.equal(vm.duration(now - 252_000, now), '4m12s');
  assert.equal(vm.duration(now - 3_900_000, now), '1h05m');
  assert.equal(vm.clock(now, true), '14:02:11 UTC');
});

// Rules of the view model (src/view-model.ts), on inputs of the test's own. Runs on the compiled modules in .cache/test.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import * as vm from '../.cache/test/web/src/view-model.js';
import { TAIL_ENTRIES, TAIL_SIZE } from '../.cache/test/web/src/model.js';

const item = (id, over = {}) => ({ key: `p/${id}`, project: 'p', projectName: 'alpha', host: 'h1', id, kind: 'q', status: 'pending', session: 's1', rev: 1, title: id, created: 0, updated: 0, ...over });
const session = (key, over = {}) => ({ key, id: 's1', host: 'h1', user: 'ada', cwd: '~/alpha', name: key, firstMessage: '', project: 'p', projectName: 'alpha', started: null, busy: false, since: null, inbox: true, prompts: true, ...over });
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

test('hosts come from the roster: one row for a user on a host, with how many of its sessions work and the inboxes they share', () => {
  const rows = vm.hostRows([session('r1', { busy: true }), session('r2', { inbox: false, projectName: 'beta' }), session('r3', { host: 'h2', projectName: 'gamma' }), session('r4', { user: 'bob' })]);
  assert.deepEqual(rows.map((row) => [vm.account(row), row.sessions.length, row.working, row.shared]),
    [['ada@h1', 2, 1, ['alpha']], ['bob@h1', 1, 0, ['alpha']], ['ada@h2', 1, 0, ['gamma']]]);
  assert.equal(vm.account({ user: '', host: 'h3' }), 'h3');
});

test('a session is called by its name, without one by the beginning of its first prompt, and before that it is new', () => {
  const said = 'Fix the importer';
  assert.equal(vm.sessionTitle(session('r1', { name: 'docs', firstMessage: said })), 'docs');
  assert.equal(vm.sessionTitle(session('r1', { name: '', firstMessage: said })), said);
  assert.equal(vm.sessionTitle(session('r1', { name: '', firstMessage: '' })), vm.UNTITLED);
  // The end of a long id, which is where time-based ids differ; a short one whole.
  assert.equal(vm.shortId('019b2f40-7c1e-7aa2-9d3e-5f6a7b8c9d01'), '…7b8c9d01');
  assert.equal(vm.shortId('s1'), 's1');
});

test('sessions are listed by host and user, the newest first, and a row keeps its place whatever its session does', () => {
  const listed = (sessions) => vm.sessionGroups(sessions).map((fleet) => [vm.account(fleet), fleet.rows.map((row) => row.key)]);
  const sessions = [session('old', { started: 10 }), session('new', { started: 30 }), session('unknown', { id: 's0' }), session('mid', { started: 20 }),
    session('other-user', { user: 'bob', started: 99 }), session('other-host', { host: 'h0', started: 5 })];
  const order = [['ada@h0', ['other-host']], ['ada@h1', ['new', 'mid', 'old', 'unknown']], ['bob@h1', ['other-user']]];
  assert.deepEqual(listed(sessions), order);
  assert.deepEqual(vm.sessionOrder(sessions).map((row) => row.key), ['other-host', 'new', 'mid', 'old', 'unknown', 'other-user']);
  // The older ones working while the newer rest, all renamed, and sent in another order by the server: the same list.
  const moved = sessions.map((row) => ({ ...row, busy: row.key === 'old' || row.key === 'unknown', since: 77, name: `z ${row.key}` })).reverse();
  assert.deepEqual(listed(moved), order);
  // Two connections of one session, or two sessions created in the same instant, stand in one order.
  const twins = [session('b', { started: 1 }), session('a', { started: 1 })];
  assert.deepEqual(listed(twins), listed([...twins].reverse()));
});

test('a tail that is full says so: by number, or by size when its entries are large', () => {
  const entry = (text) => ({ key: 0, at: null, kind: 'output', label: 'bash', text, cut: false, failed: false });
  const many = (count, text) => Array.from({ length: count }, () => entry(text));
  assert.equal(vm.tailFull(many(TAIL_ENTRIES - 1, 'short')), false);
  assert.equal(vm.tailFull(many(TAIL_ENTRIES, 'short')), true);
  // Fewer than a tail's number of entries, but as much text as a tail takes: another one would push the oldest out.
  const large = 'x'.repeat(5000), fit = Math.floor(TAIL_SIZE / 5000);
  assert.ok(fit < TAIL_ENTRIES);
  assert.equal(vm.tailFull(many(fit, large)), true);
  assert.equal(vm.tailFull(many(Math.floor(fit / 2), large)), false);
});

test('a directory is shortened before its last name, and a text is read in passing by its first line that says something', () => {
  assert.deepEqual(vm.pathParts('~/src/tidepool'), { head: '~/src', tail: '/tidepool' });
  assert.deepEqual(vm.pathParts('/srv'), { head: '', tail: '/srv' });
  assert.deepEqual(vm.pathParts('~'), { head: '', tail: '~' });
  assert.deepEqual(vm.pathParts('/'), { head: '', tail: '/' });
  assert.deepEqual(vm.pathParts('~/src/tidepool/'), { head: '~/src', tail: '/tidepool/' });
  for (const path of ['~/src/tidepool', '/srv', '~', '/', '', 'relative/dir']) { const { head, tail } = vm.pathParts(path); assert.equal(head + tail, path); }
  assert.equal(vm.peek('\n  \n  command: make\ntimeout: 5'), 'command: make');
  assert.equal(vm.peek(' \n\t'), '');
});

test('reading an item after an unconfirmed send tells a change from none by revision or status', () => {
  const before = item('A', { rev: 3 });
  assert.equal(vm.afterUncertain(before, { ...before, rev: 4 }), 'changed');
  assert.equal(vm.afterUncertain(before, { ...before, status: 'answered' }), 'changed');
  assert.equal(vm.afterUncertain(before, { ...before }), 'unchanged');
});

test('times: relative ages, running durations, how long something has been so', () => {
  const now = Date.UTC(2026, 0, 15, 14, 2, 11);
  assert.equal(vm.ago(now - 30_000, now), 'now');
  assert.equal(vm.ago(now - 12 * 60_000, now), '12m');
  assert.equal(vm.ago(now - 125 * 60_000, now), '2h 5m');
  assert.equal(vm.ago(now - 49 * 3_600_000, now), '2d');
  assert.equal(vm.duration(now - 252_000, now), '4m12s');
  assert.equal(vm.duration(now - 3_900_000, now), '1h05m');
  assert.deepEqual([30_000, 59_999, 60_000, 59 * 60_000, 125 * 60_000, 49 * 3_600_000, -5_000].map((elapsed) => vm.span(now - elapsed, now)), ['', '', '1m', '59m', '2h', '2d', '']);
});

test('a time is shown as the clock of its reader shows it, as short as tells it apart from another day', () => {
  const HOUR = 3_600_000, now = Date.UTC(2026, 0, 15, 14, 2, 11);
  const utc = () => 0, east = () => 5 * 60 + 30, west = () => -8 * 60;
  assert.equal(vm.clock(now, utc, true), '14:02:11');
  assert.equal(vm.clock(now, east), '19:32');
  assert.equal(vm.clock(now, west), '06:02');
  // Today, on an earlier day of the last week, earlier this year, in another year.
  assert.equal(vm.stamp(now - 3 * HOUR, now, utc), '11:02');
  assert.equal(vm.stamp(now - 27 * HOUR, now, utc), 'Wed 11:02');
  assert.equal(vm.stamp(now - 6 * 24 * HOUR, now, utc), 'Fri 14:02');
  assert.equal(vm.stamp(now - 7 * 24 * HOUR, now, utc), '8 Jan');
  assert.equal(vm.stamp(Date.UTC(2025, 11, 31, 23, 0), now, utc), '31 Dec 2025');
  // A host's clock that is a few minutes ahead of the reader's, across midnight: still a time, not tomorrow's date.
  const beforeMidnight = Date.UTC(2026, 0, 15, 23, 58);
  assert.equal(vm.stamp(beforeMidnight + 5 * 60_000, beforeMidnight, utc), '00:03');
  assert.equal(vm.stamp(beforeMidnight + 3 * 24 * HOUR, beforeMidnight, utc), '18 Jan');
  // Which day it is depends on where the reader is: 23:30 UTC yesterday is today further east, and 07:00 UTC
  // today is still yesterday on the west coast.
  const late = Date.UTC(2026, 0, 14, 23, 30);
  assert.equal(vm.stamp(late, now, utc), 'Wed 23:30');
  assert.equal(vm.stamp(late, now, east), '05:00');
  assert.equal(vm.stamp(Date.UTC(2026, 0, 15, 7, 0), now, west), 'Wed 23:00');
  assert.equal(vm.dateTime(late, east), '15 Jan 2026, 05:00');
  // The offset is the one in force at that instant, not today's: a summer time seen from winter.
  const summer = (at) => (at < Date.UTC(2025, 9, 26, 1) ? 60 : 0);
  assert.equal(vm.dateTime(Date.UTC(2025, 6, 1, 12, 0), summer), '1 Jul 2025, 13:00');
});

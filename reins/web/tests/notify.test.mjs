// Rules of the notifications (src/notify.ts): which items begin to wait, and what a notification says. Runs on the
// compiled modules in .cache/test.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import * as notify from '../.cache/test/web/src/notify.js';

const item = (id, over = {}) => ({ key: `p:${id}`, project: 'p', projectName: 'alpha', host: 'h1', id, kind: 'q', status: 'pending', session: 's1', rev: 1, title: `title of ${id}`, created: 0, updated: 0, ...over });
const session = (project, over = {}) => ({ key: `r-${project}`, id: 's1', host: 'h1', user: 'ada', cwd: '~/alpha', name: project, firstMessage: '', project, projectName: 'alpha', started: null, busy: false, since: null, inbox: true, prompts: true, ...over });
/** Complete lists while the projects named are connected, each with a session that shares its inbox. */
const only = (projects, ...items) => ({ connection: 'live', loading: false, sessions: projects.map((project) => session(project)), items });
const live = (...items) => only(['p', 'o'], ...items);
const other = (project, id, over = {}) => item(id, { key: `${project}:${id}`, project, ...over });
/** Feeds the snapshots in order; the ids that began to wait and the keys that stopped, per snapshot. */
const run = (...snapshots) => {
  let seen = notify.UNSEEN;
  return snapshots.map((snapshot) => { const step = notify.watch(seen, snapshot); seen = step.seen; return { began: step.began.map((entry) => entry.id), ended: [...step.ended] }; });
};
const began = (...snapshots) => run(...snapshots).map((step) => step.began);

test('what waits when the lists are first read is known, not new; lists that are not complete say nothing', () => {
  const waiting = [item('Q1'), item('OA1', { kind: 'oa' }), item('A1', { kind: 'a', status: 'unread' })];
  assert.deepEqual(began(live(...waiting), live(...waiting)), [[], []]);
  // The lists are still being read, or the connection is not live: what is in them is neither known nor new.
  assert.deepEqual(began({ ...live(), connection: 'connecting', loading: true }, { ...live(waiting[0]), loading: true }, live(...waiting), live(...waiting, item('Q2'))), [[], [], [], ['Q2']]);
  assert.deepEqual(began(live(), { ...live(item('Q1')), loading: true }, { ...live(item('Q1')), connection: 'lost' }, live(item('Q1'))), [[], [], [], ['Q1']]);
});

test('a question, an operator action and an answer that begin to wait are each told once', () => {
  const q = item('Q1'), oa = item('OA1', { kind: 'oa' }), a = item('A1', { kind: 'a', status: 'unread' });
  assert.deepEqual(began(live(), live(q), live(q, oa), live(q, oa, a), live(q, oa, a)), [[], ['Q1'], ['OA1'], ['A1'], []]);
  assert.deepEqual(began(live(), live(item('Q2', { status: 'blocked' }))), [[], ['Q2']]);
});

test("the person's own question waits for the model until it is answered; what is closed does not wait", () => {
  const asked = item('A1', { kind: 'a', status: 'asked' });
  assert.deepEqual(began(live(), live(asked), live({ ...asked, status: 'unread', rev: 2 }), live({ ...asked, status: 'viewed', rev: 3 })), [[], [], ['A1'], []]);
  assert.deepEqual(began(live(), live(...['answered', 'done', 'dismissed', 'viewed'].map((status, index) => item(`I${index}`, { status })))), [[], []]);
});

test('an item that goes on waiting is not told again; one that was closed and waits again is', () => {
  const q = item('Q1');
  const steps = run(live(), live(q), live({ ...q, status: 'blocked', rev: 2 }), live({ ...q, status: 'pending', rev: 3 }), live({ ...q, status: 'answered', rev: 4 }), live({ ...q, status: 'pending', rev: 5 }));
  assert.deepEqual(steps.map((step) => step.began), [[], ['Q1'], [], [], [], ['Q1']]);
  assert.deepEqual(steps.map((step) => step.ended), [[], [], [], [], ['p:Q1'], []]);
});

test('an item that left with its project and comes back still waiting has not begun to wait', () => {
  const q = item('Q1'), stays = other('o', 'Q9'), both = ['p', 'o'];
  const steps = run(only(both, q, stays), only(['o'], stays), only(both, q, stays), only(['o'], stays), only(both, { ...q, status: 'answered', rev: 2 }, stays), only(['o'], stays), only(both, { ...q, status: 'pending', rev: 3 }, stays));
  assert.deepEqual(steps.map((step) => step.began), [[], [], [], [], [], [], ['Q1']]);
  // Leaving is not the end of waiting: only an item that is listed and does not wait has stopped.
  assert.deepEqual(steps.map((step) => step.ended), [[], [], [], [], ['p:Q1'], [], []]);
});

test("what waits in a project when it first connects is known, as when the page opens; what begins to wait there afterwards is new", () => {
  const q = item('Q1'), n1 = other('n', 'N1'), n2 = other('n', 'N2', { kind: 'oa' }), n3 = other('n', 'N3');
  assert.deepEqual(began(only(['p'], q), only(['p', 'n'], q, n1, n2), only(['p', 'n'], q, n1, n2, n3), only(['p', 'n'], q, n1, n2, n3)), [[], [], ['N3'], []]);
  // A project whose inbox was connected without an item has been seen: its first item is new.
  assert.deepEqual(began(only(['p', 'n']), only(['p', 'n'], n1)), [[], ['N1']]);
  // Connected is a session that shares its inbox, in lists that are complete.
  const unshared = { ...only(['p']), sessions: [session('p'), session('n', { inbox: false })] };
  assert.deepEqual(began(unshared, only(['p', 'n'], n1, n2), only(['p', 'n'], n1, n2, n3)), [[], [], ['N3']]);
  assert.deepEqual(began(only(['p']), { ...only(['p', 'n']), loading: true }, only(['p', 'n'], n1, n2)), [[], [], []]);
});

test('a project that left and comes back brings as new only what did not wait before', () => {
  const n1 = other('n', 'N1'), n2 = other('n', 'N2');
  assert.deepEqual(began(only(['p', 'n'], n1), only(['p']), only(['p', 'n'], n1, n2)), [[], [], ['N2']]);
});

test('up to three that begin to wait together are told one by one, more as one that counts them', () => {
  const four = ['Q1', 'Q2', 'Q3', 'Q4'].map((id) => item(id));
  assert.deepEqual(notify.notices(four.slice(0, 3), []).map((notice) => [notice.note.tag, notice.open, notice.keys]), four.slice(0, 3).map((entry) => [entry.key, entry.key, [entry.key]]));
  const [count, ...rest] = notify.notices(four, []);
  assert.equal(rest.length, 0);
  assert.deepEqual([count.note.title, count.open, count.keys], ['Reins', null, four.map((entry) => entry.key)]);
  assert.match(count.note.body, /^4 /);
  assert.ok(four.every((entry) => entry.key !== count.note.tag), 'the tag of the count is no item\'s');
  // The count that replaces an open one counts its items too.
  const [again] = notify.notices(four, ['p:Q7', 'p:Q8']);
  assert.match(again.note.body, /^6 /);
  assert.deepEqual(again.keys, ['p:Q7', 'p:Q8', ...four.map((entry) => entry.key)]);
  assert.equal(again.note.tag, count.note.tag);
});

test('a notification names the project, the id and the title, an answer as answered, and nothing else of the item', () => {
  const texts = (entry) => notify.notices([entry], [])[0].note;
  assert.deepEqual(texts(item('Q41', { title: 'Reject the file?', context: 'secret context', options: ['one'] })), { tag: 'p:Q41', title: 'Reins · alpha', body: 'Q41 Reject the file?' });
  assert.equal(texts(item('OA12', { kind: 'oa', title: 'Apply the migration' })).body, 'OA12 Apply the migration');
  assert.equal(texts(item('A19', { kind: 'a', status: 'unread', title: 'Did it change?' })).body, 'A19 answered: Did it change?');
  // Remote text stays as it was written.
  assert.equal(texts(item('Q7', { title: '<img src=x> & "x"' })).body, 'Q7 <img src=x> & "x"');
});

test('a long text is cut to 200 UTF-16 units and ends in an ellipsis, never in half a character', () => {
  const body = (title) => notify.notices([item('Q1', { title })], [])[0].note.body;
  assert.equal(body('x'.repeat(197)), `Q1 ${'x'.repeat(197)}`);
  assert.equal(body('x'.repeat(198)), `Q1 ${'x'.repeat(196)}…`);
  assert.equal(body('x'.repeat(5000)).length, 200);
  // The 199th unit would be the first half of an emoji: it goes with its second half.
  const cut = body(`${'x'.repeat(195)}😀😀`);
  assert.equal(cut, `Q1 ${'x'.repeat(195)}…`);
  assert.equal(notify.notices([item('Q1', { projectName: 'n'.repeat(500) })], [])[0].note.title.length, 200);
});

test('the control is on only while the person chose it and the browser permits it', () => {
  const states = (chosen) => ['default', 'granted', 'denied', 'unavailable'].map((permission) => notify.bellOf(permission, chosen));
  assert.deepEqual(states(true), ['off', 'on', 'blocked', 'unavailable']);
  assert.deepEqual(states(false), ['off', 'off', 'blocked', 'unavailable']);
});

import assert from 'node:assert/strict';
import { test } from 'node:test';
import * as api from '../.cache/test/generated/typescript/reins/api/index.js';
import { LocalLink } from '../.cache/test/web/src/link.js';
import { LiveClient } from '../.cache/test/web/src/live.js';
import { TAIL_ENTRIES, TAIL_SIZE } from '../.cache/test/web/src/model.js';
import { entry, exercise, fixture, full, presence, project, summary, time, until } from './contract.mjs';

const session = (route, version) => new api.Session(route, presence(version));
const unused = async () => assert.fail('Unexpected call');
const success = value => ({ ok: true, value });

test('project and prompt contract over the in-process link', async () => {
  const host = fixture();
  const link = new LocalLink(async (target, command) => {
    if (command instanceof api.Command_Prompt || command instanceof api.Command_Rename) assert.equal(target.route, 'route');
    else assert.equal(target.projectKey, project);
    return success(host.answer(command));
  }, unused);
  await exercise(link, host, () => link.publish([session('route', '1')]), () => link.publish([]));
});

test('collapse duplicate bridges but not same-named projects and ignore superseded pages', async () => {
  const held = Promise.withResolvers();
  const second = 'b'.repeat(64);
  let first = true;
  const link = new LocalLink(async target => {
    if (first) { first = false; return held.promise; }
    return success(new api.Result_Page([summary('Q1', target.projectKey === second ? 5 : 6)], undefined));
  }, unused);
  let state;
  const client = new LiveClient(link, s => { state = s; });
  link.publish([session('1', 'old')]);
  link.publish([session('2', 'new'), session('3', 'new'), new api.Session('4', presence('v').with({ projectKey: second }))]);
  held.resolve(success(new api.Result_Page([summary('Q1', 1)], undefined)));
  await until(() => !state.loading);
  assert.deepEqual(state.items.map(i => [i.project, i.rev]), [[project, 6], [second, 5]]);
  const original = state.sessions[0];
  link.publish([session('3', 'new')]);
  assert.deepEqual(await client.prompt(original, 'not for the replacement'), { ok: false, error: 'offline' });
  assert.deepEqual(await client.rename(original, 'not for the replacement'), { ok: false, error: 'offline' });
  await until(() => !state.loading);
  assert.equal(state.items.length, 1);
  link.disconnect();
  assert.equal(state.connection, 'lost');
  assert.equal((await client.update(state.items[0], 'answer', 'no')).error, 'offline');
  link.publish([]);
  assert.equal(state.items.length, 0);
  client.close();
});

test('a late detail cannot roll back the newer revision already visible in the list', async () => {
  const held = Promise.withResolvers();
  let rev = 1;
  const link = new LocalLink(async (_, command) => command instanceof api.Command_ListInbox
    ? success(new api.Result_Page([summary('Q1', rev)], undefined)) : held.promise, unused);
  let state;
  const client = new LiveClient(link, s => { state = s; });
  link.publish([session('1', 'old')]);
  await until(() => !state.loading);
  const old = client.read(state.items[0]);
  rev++;
  link.publish([session('1', 'new')]);
  await until(() => state.items[0]?.rev === 2);
  held.resolve(success(full(summary('Q1', 1), 1)));
  assert.deepEqual(await old, { ok: false, error: 'conflict' });
  client.close();
});

test('a change that Pi saved is listed at once, before the inbox is read again; one that was refused or not confirmed is not', async () => {
  const saved = (command) => new api.Result_Saved(command.id, command.revision + 1);
  for (const [change, status] of [['answer', 'answered'], ['done', 'done'], ['dismiss', 'dismissed'], ['viewed', 'viewed'], ['followup', 'pending']]) {
    const reread = Promise.withResolvers();
    let reads = 0, reply = saved;
    const link = new LocalLink(async (_, command) => {
      if (command instanceof api.Command_UpdateItem) return success(reply(command));
      if (reads++ > 0) await reread.promise;
      return success(new api.Result_Page([summary('Q1', 1), summary('Q2', 1)], undefined));
    }, unused);
    let state;
    const client = new LiveClient(link, s => { state = s; });
    link.publish([session('1', 'v')]);
    await until(() => !state.loading);
    const listed = () => state.items.map(i => [i.id, i.status, i.rev]);
    const [first, second] = state.items;
    assert.deepEqual(await client.update(first, change, 'text'), { ok: true, value: { rev: 2 } });
    assert.deepEqual(listed(), [['Q1', status, 2], ['Q2', 'pending', 1]], change);
    for (const [other, error] of [[() => new api.Result_Refused(api.Failure.Conflict), 'conflict'], [() => new api.Result_Saved('Q2', 7), 'uncertain']]) {
      reply = other;
      assert.deepEqual(await client.update(second, change, 'text'), { ok: false, error });
      assert.deepEqual(listed(), [['Q1', status, 2], ['Q2', 'pending', 1]], `${change}: ${error}`);
    }
    reread.resolve();
    client.close();
  }
});

test('refuse a detail whose revision changed between activity pages', async () => {
  let rev = 1;
  const link = new LocalLink(async (_, command) => {
    if (command instanceof api.Command_ListInbox) return success(new api.Result_Page([summary('Q1', rev)], undefined));
    if (command.activityOffset) rev++;
    return success(full(summary('Q1', rev), command.activityOffset));
  }, unused);
  let state;
  const client = new LiveClient(link, s => { state = s; });
  link.publish([session('1', 'v')]);
  await until(() => !state.loading);
  assert.deepEqual(await client.read(state.items[0]), { ok: false, error: 'conflict' });
  await until(() => state.items[0].rev === 2);
  client.close();
});

// These sessions share an inbox as well; its list is read beside the tail and holds nothing.
const emptyInbox = async () => success(new api.Result_Page([], undefined));

test('a session is listed with where it runs, what it is called and its times; a time that is no time is none', () => {
  const link = new LocalLink(emptyInbox, unused);
  let state;
  const client = new LiveClient(link, s => { state = s; });
  const later = '2026-03-04T09:30:00.000Z';
  link.publish([new api.Session('a', presence('1').with({ since: later })),
    new api.Session('b', presence('1').with({ user: '', name: '', firstMessage: '', startedAt: undefined, since: 'yesterday' }))]);
  const [a, b] = state.sessions;
  assert.deepEqual([a.host, a.user, a.cwd, a.projectName, a.name, a.firstMessage], ['computer', 'ada', '~/one', 'one', 'Fix parser', 'Fix the parser first']);
  assert.deepEqual([a.started, a.since], [Date.parse(time), Date.parse(later)]);
  assert.deepEqual([b.user, b.name, b.firstMessage, b.started, b.since], ['', '', '', null, null]);
  client.close();
});

test('a name is an answer only when the session says which name it set', async () => {
  const answers = [new api.Result_Renamed('importer'), new api.Result_Submitted(false), new api.Result_Refused(api.Failure.Uncertain)];
  const link = new LocalLink(async (_, command) => success(command instanceof api.Command_Rename ? answers.shift() : new api.Result_Page([], undefined)), unused);
  let state;
  const client = new LiveClient(link, s => { state = s; });
  link.publish([session('a', '1')]);
  const [a] = state.sessions;
  const before = a.name;
  assert.deepEqual(await client.rename(a, 'importer'), { ok: true, value: { name: 'importer' } });
  // The session is listed by the name it said it has, before its server announces it again.
  assert.notEqual(before, 'importer');
  assert.equal(state.sessions[0].name, 'importer');
  assert.deepEqual(await client.rename(a, 'another'), { ok: false, error: 'uncertain' });
  assert.deepEqual(await client.rename(a, 'another'), { ok: false, error: 'uncertain' });
  assert.equal(state.sessions[0].name, 'importer');
  client.close();
});

test('the watched session has the tail its server sent, extended in order; nothing of another route or of an unreceived tail', () => {
  const link = new LocalLink(emptyInbox, unused);
  let state;
  const client = new LiveClient(link, s => { state = s; });
  link.publish([session('a', '1'), session('b', '1')]);
  assert.equal(state.transcript, null);
  const [a, b] = state.sessions;
  client.watch(a);
  assert.deepEqual(link.watches, ['a']);
  assert.deepEqual(state.transcript, { session: 'a', entries: null });
  link.say('a', false, [entry('continues nothing', time)]);
  link.say('b', true, [entry('not asked for', time)]);
  assert.equal(state.transcript.entries, null);
  // A session that has sent its server nothing is known to be empty, which is not the same as not known yet.
  link.say('a', true, []);
  assert.deepEqual(state.transcript, { session: 'a', entries: [] });
  link.say('a', true, [entry('one', time), new api.Entry('not a time', api.EntryKind.Output, 'bash', 'two', true, true)]);
  link.say('a', false, [entry('three', time)]);
  assert.deepEqual(state.transcript.entries.map(e => [e.kind, e.label, e.text, e.at, e.cut, e.failed]),
    [['assistant', '', 'one', Date.parse(time), false, false], ['output', 'bash', 'two', null, true, true], ['assistant', '', 'three', Date.parse(time), false, false]]);
  link.say('a', true, [entry('another branch', time)]);
  assert.deepEqual(state.transcript.entries.map(e => e.text), ['another branch']);
  // An entry keeps its identity for the view; a replaced tail does not reuse one.
  link.say('a', false, [entry('next', time)]);
  const keys = state.transcript.entries.map(e => e.key);
  link.say('a', false, [entry('later', time)]);
  assert.deepEqual(state.transcript.entries.map(e => e.key).slice(0, 2), keys);
  assert.equal(new Set([...keys, ...state.transcript.entries.map(e => e.key), 1, 2, 3]).size, 6);

  client.watch(b);
  assert.deepEqual(link.watches, ['a', 'b']);
  assert.deepEqual(state.transcript, { session: 'b', entries: null });
  link.say('a', false, [entry('late for the route left behind', time)]);
  assert.equal(state.transcript.entries, null);
  client.watch(null);
  assert.deepEqual([link.watches.at(-1), state.transcript], [null, null]);
  client.close();
});

test('a tail that is sent again keeps the identity of the entries it repeats: the same tail, one that lost its oldest and gained a new one, another branch up to where it differs', () => {
  const link = new LocalLink(emptyInbox, unused);
  let state;
  const client = new LiveClient(link, s => { state = s; });
  link.publish([session('a', '1')]);
  client.watch(state.sessions[0]);
  // Two entries may be equal: each keeps its own identity, in order.
  const texts = ['one', 'two', 'two', 'three'];
  const say = list => link.say('a', true, list.map(text => entry(text, time)));
  const keys = () => state.transcript.entries.map(e => e.key);
  say(texts);
  const first = keys();
  assert.equal(new Set(first).size, texts.length);
  // This page's connection returns and the server sends what it holds.
  link.disconnect();
  link.reconnect();
  say(texts);
  assert.deepEqual(keys(), first);
  say([...texts.slice(1), 'four']);
  assert.deepEqual(keys().slice(0, 3), first.slice(1));
  assert.ok(!first.includes(keys()[3]));
  const before = keys();
  say(['two', 'two', 'another way']);
  assert.deepEqual(keys().slice(0, 2), before.slice(0, 2));
  assert.ok(![...first, ...before].includes(keys()[2]));
  client.close();
});

test('the page holds no more of a session than its server: the oldest entries go by number and by size, one frame at a time', () => {
  const link = new LocalLink(emptyInbox, unused);
  let state;
  const client = new LiveClient(link, s => { state = s; });
  link.publish([session('a', '1')]);
  client.watch(state.sessions[0]);
  link.say('a', true, []);
  const shown = () => state.transcript.entries.map(e => e.text.slice(0, 8));
  for (let n = 0; n < TAIL_ENTRIES + 7; n++) link.say('a', false, [entry(`line ${String(n).padStart(3, '0')}`, time)]);
  assert.deepEqual([shown().length, shown()[0], shown().at(-1)], [TAIL_ENTRIES, 'line 007', `line ${TAIL_ENTRIES + 6}`]);

  // Entries of the largest size a server takes: it keeps as many as fit its size bound, and so does the page.
  const large = n => entry(`big ${String(n).padStart(4, '0')}` + 'x'.repeat(8000 - 8), time);
  const weight = 8000 + time.length;
  const fit = Math.floor(TAIL_SIZE / weight);
  link.say('a', true, [large(0)]);
  for (let n = 1; n <= fit + 2; n++) link.say('a', false, [large(n)]);
  assert.ok(fit < TAIL_ENTRIES);
  assert.deepEqual([shown().length, shown()[0], shown().at(-1)], [fit, 'big 0003', `big ${String(fit + 2).padStart(4, '0')}`]);
  client.close();
});

test('a tail leaves with its session and is asked for again on every connection; a lost connection keeps what was read', () => {
  const link = new LocalLink(emptyInbox, unused);
  let state;
  const client = new LiveClient(link, s => { state = s; });
  link.publish([session('a', '1'), session('b', '1')]);
  const [a, b] = state.sessions;
  client.watch(a);
  link.say('a', true, [entry('held', time)]);

  link.disconnect();
  assert.deepEqual(state.transcript.entries.map(e => e.text), ['held']);
  // A session chosen while the connection is lost is listed but not read yet: that is not the same as gone.
  client.watch(b);
  assert.deepEqual([link.watches, state.transcript], [['a'], { session: 'b', entries: null }]);
  client.watch(a);
  assert.deepEqual(state.transcript, { session: 'a', entries: null });
  link.publish([session('a', '1'), session('b', '1')]);
  assert.deepEqual(link.watches, ['a', 'a']);
  link.say('a', true, [entry('sent again', time)]);
  assert.deepEqual(state.transcript.entries.map(e => e.text), ['sent again']);
  link.disconnect();
  link.publish([session('a', '1'), session('b', '1')]);
  assert.deepEqual([link.watches, state.transcript.entries.map(e => e.text)], [['a', 'a', 'a'], ['sent again']]);

  // The session reconnects: its Pi has another route, and what was read of the old one is gone with it.
  link.publish([session('c', '1')]);
  assert.deepEqual([link.watches.at(-1), state.transcript], [null, null]);
  link.say('a', false, [entry('for a route that left', time)]);
  assert.equal(state.transcript, null);
  // Nothing read stays with a page that is signed out, out of step or closed.
  client.watch(state.sessions[0]);
  link.say('c', true, [entry('private', time)]);
  assert.deepEqual(state.transcript.entries.map(e => e.text), ['private']);
  link.signal('signed-out');
  assert.deepEqual([state.sessions, state.transcript], [[], null]);
  client.close();
});

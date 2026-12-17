import assert from 'node:assert/strict';
import { test } from 'node:test';
import * as api from '../.cache/test/generated/typescript/reins/api/index.js';
import { LocalLink } from '../.cache/test/web/src/link.js';
import { LiveClient } from '../.cache/test/web/src/live.js';
import { exercise, fixture, full, presence, project, summary, until } from './contract.mjs';

const session = (route, version) => new api.Session(route, presence(version));
const unused = async () => assert.fail('Unexpected call');
const success = value => ({ ok: true, value });

test('project and prompt contract over the in-process link', async () => {
  const host = fixture();
  const link = new LocalLink(async (target, command) => {
    if (command instanceof api.Command_Prompt) assert.equal(target.route, 'route');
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

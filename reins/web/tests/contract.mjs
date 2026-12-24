import assert from 'node:assert/strict';
import { setTimeout as sleep } from 'node:timers/promises';
import * as api from '../.cache/test/generated/typescript/reins/api/index.js';
import { LiveClient } from '../.cache/test/web/src/live.js';

export const project = '8'.repeat(64);
export const session = 'unique-session';
export const time = '2026-03-04T00:02:00.000Z';
export const presence = version => new api.Presence('computer', 'ada', '~/one', project, 'one', session, 'Fix parser', 'Fix the parser first', time, false, time, true, true, version);
export const entry = (text, at) => new api.Entry(at, api.EntryKind.Assistant, '', text, false, false);
export const summary = (id, version) => new api.Summary(id, version, api.ItemStatus.Pending, `Title ${id}`, time, session, time);
export const full = (row, offset) => new api.Result_Detail(new api.Item(row, 'Question', 'Context', undefined,
  new api.Content_Question(['one', 'two'], [2], 'two', undefined),
  [new api.Activity('comment', offset === 0 ? 'recent' : 'older', time)], offset === 0 ? 1 : undefined));

export async function until(predicate) {
  const deadline = Date.now() + 5000;
  while (!predicate()) {
    if (Date.now() >= deadline) assert.fail('No matching live state');
    await sleep(10);
  }
}

/** A bridge that changes one question between a browser read and its write. */
export function fixture() {
  const received = [];
  let revision = 1;
  function answer(command) {
    if (command instanceof api.Command_ListInbox) {
      const rows = command.offset === 0 ? [summary('Q1', revision)] : [summary('Q2', 4)];
      return new api.Result_Page(rows, command.offset === 0 ? 1 : undefined);
    }
    if (command instanceof api.Command_ReadItem) return full(summary(command.id, revision), command.activityOffset);
    if (command instanceof api.Command_UpdateItem) {
      if (command.revision !== revision) return new api.Result_Refused(api.Failure.Conflict);
      received.push(command.change.text);
      return new api.Result_Saved(command.id, ++revision);
    }
    if (command instanceof api.Command_Prompt) {
      received.push(command.text);
      return new api.Result_Submitted(true);
    }
    // As pi: the name it set is the one it was given without the space around it.
    if (command instanceof api.Command_Rename) {
      received.push(command.name);
      return new api.Result_Renamed(command.name.trim());
    }
    throw new Error('unexpected command');
  }
  return { received, answer, edit: () => { revision++; } };
}

export async function exercise(link, host, attach, detach) {
  let state;
  const client = new LiveClient(link, s => { state = s; });
  try {
    await attach();
    await until(() => state?.connection === 'live' && state.sessions.length && !state.loading);
    assert.deepEqual(state.items.map(i => i.id), ['Q1', 'Q2']);
    const [item] = state.items, [target] = state.sessions;
    assert.equal(item.session, target.id);
    const detail = await client.read(item);
    assert.ok(detail.ok);
    assert.deepEqual(detail.value.activity.map(entry => entry.text), ['older', 'recent']);
    assert.deepEqual(detail.value.recommended.map(i => detail.value.options[i]), ['two']);
    host.edit();
    assert.deepEqual(await client.update(item, 'answer', 'stale'), { ok: false, error: 'conflict' });
    await until(() => state.items[0]?.rev === 2);
    assert.deepEqual(host.received, []);
    assert.deepEqual(await client.update(state.items[0], 'answer', 'correct'), { ok: true, value: { rev: 3 } });
    await until(() => state.items[0]?.rev === 3);
    assert.deepEqual(await client.prompt(target, 'next'), { ok: true, value: { busy: true } });
    assert.deepEqual(await client.rename(target, ' importer '), { ok: true, value: { name: 'importer' } });
    await detach();
    await until(() => state.sessions.length === 0);
    assert.equal(state.items.length, 0);
    assert.deepEqual(await client.prompt(target, 'late'), { ok: false, error: 'offline' });
    assert.deepEqual(await client.rename(target, 'late'), { ok: false, error: 'offline' });
    assert.deepEqual(host.received, ['correct', 'next', ' importer ']);
  } finally { client.close(); }
}

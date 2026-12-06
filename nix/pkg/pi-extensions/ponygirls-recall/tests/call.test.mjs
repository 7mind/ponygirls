// One call of recall, with scripted sources and a clock that only the test moves: which sources are asked, that a
// chosen mode or date is never dropped, the bounds of time, and that a failure stays its source's own.
import assert from 'node:assert/strict';
import test from 'node:test';
import { CALL_BOUND_MS, DEFAULT_BOUNDS, LOCAL_SOURCE_BOUND_MS, REASON_MAX_CHARS, REMOTE_SOURCE_BOUND_MS, UNREADABLE_BEGINNING_CHARS, recall } from '../src/call.ts';
import { RECALL_MODES } from '../src/source.ts';
import { ARCHIVE } from '../src/archive.ts';
import { HISTORIAN } from '../src/historian.ts';
import { NEVER, Random, finished, hitsOf, manualTimers, plainQuery, scriptedHost, scriptedSource, settled } from './fixtures.mjs';

const answering = id => ({ answer: () => hitsOf(id, 2) });
/** The statuses of results by source id. */
const statuses = results => Object.fromEntries(results.map(result => [result.id, result.status]));
/** A tool that answers only when the test says so, with a text, an outcome or an error to throw, and keeps the signal it was given. */
function held(answer) {
  const tool = { release: () => {}, signal: null, answer: (_args, signal) => {
    tool.signal = signal;
    return new Promise((resolve, reject) => { tool.release = () => answer instanceof Error ? reject(answer) : resolve(answer); });
  } };
  return tool;
}

test('only the sources that are installed and available are called; a hidden tool is unavailable and a missing one is not installed', async () => {
  const sources = ['there', 'hidden', 'missing', 'inactive', 'deferred', 'model'].map(id => scriptedSource(id));
  const host = scriptedHost({
    there_tool: answering('there'),
    hidden_tool: { exposure: 'hidden', ...answering('hidden') },
    inactive_tool: { active: false, ...answering('inactive') },
    deferred_tool: { exposure: 'deferred', active: false, ...answering('deferred') },
    model_tool: { exposure: 'model-only', ...answering('model') },
  });
  const results = await finished(recall(sources, plainQuery(), host, manualTimers(), DEFAULT_BOUNDS, NEVER));
  assert.deepEqual(results.map(result => result.id), sources.map(source => source.id), 'one result a source, in the order of the list');
  assert.deepEqual(statuses(results), { there: 'answered', hidden: 'unavailable', missing: 'not-installed', inactive: 'unavailable', deferred: 'answered', model: 'unavailable' });
  assert.deepEqual(host.calls.map(call => call.tool), ['there_tool', 'deferred_tool'], 'nothing else was called');
  const reason = id => results.find(result => result.id === id).reason;
  assert.equal(reason('hidden'), 'its tool hidden_tool is withdrawn: hidden offers it while it is switched on', "the reason is the one the source's extension documents");
  assert.equal(reason('missing'), 'its tool missing_tool is not registered in this session');
  assert.equal(reason('inactive'), 'its tool inactive_tool is registered but not active in this session, so no tool can call it');
  assert.equal(reason('model'), 'its tool model_tool is declared to the model only, so no tool can call it');
});

test('what is there is read at each call: a tool withdrawn between two calls is not called by the second', async () => {
  const tools = { one_tool: { exposure: 'direct', ...answering('one') } };
  const host = scriptedHost(tools);
  const sources = [scriptedSource('one')];
  assert.deepEqual(statuses(await finished(recall(sources, plainQuery(), host, manualTimers(), DEFAULT_BOUNDS, NEVER))), { one: 'answered' });
  tools.one_tool.exposure = 'hidden';
  assert.deepEqual(statuses(await finished(recall(sources, plainQuery(), host, manualTimers(), DEFAULT_BOUNDS, NEVER))), { one: 'unavailable' });
  delete tools.one_tool;
  assert.deepEqual(statuses(await finished(recall(sources, plainQuery(), host, manualTimers(), DEFAULT_BOUNDS, NEVER))), { one: 'not-installed' });
  assert.equal(host.calls.length, 1);
});

test('sources narrows the call to the sources it names, in the order of the list', async () => {
  const sources = ['a', 'b', 'c'].map(id => scriptedSource(id));
  const host = scriptedHost({ a_tool: answering('a'), b_tool: answering('b'), c_tool: answering('c') });
  const results = await finished(recall(sources, plainQuery({ sources: ['c', 'a'] }), host, manualTimers(), DEFAULT_BOUNDS, NEVER));
  assert.deepEqual(results.map(result => result.id), ['a', 'c']);
  assert.deepEqual(host.calls.map(call => call.tool).sort(), ['a_tool', 'c_tool']);
});

test('a chosen mode or date is never dropped: over generated calls a source that cannot apply one is not called and says why', async () => {
  const random = new Random(20261206);
  const dates = [null, '2026-12-01', '2026-11-30T10:00:00Z'];
  for (let round = 0; round < 400; round++) {
    // Sources of any abilities, and the two real ones as they are.
    const generated = Array.from({ length: 1 + random.below(4) }, (_unused, index) => scriptedSource(`s${index}`, {
      abilities: { modes: Object.fromEntries(RECALL_MODES.map(mode => [mode, random.below(2) === 0 ? null : `own-${mode}`])), project: random.below(2) === 0,
        dates: random.below(2) === 0, longestQuery: random.below(3) === 0 ? 4 + random.below(30) : null },
    }));
    const sources = [...generated, HISTORIAN, ARCHIVE];
    const host = scriptedHost(Object.fromEntries(sources.flatMap(source => source.tools.map(tool => [tool, { answer: () => '{"total":0,"hits":[]}' }]))));
    const query = plainQuery({ query: 'q'.repeat(1 + random.below(40)), mode: random.pick([null, ...RECALL_MODES]), after: random.pick(dates), before: random.pick(dates),
      scope: random.pick(['project', 'all']), limit: 1 + random.below(10) });
    const results = await finished(recall(sources, query, host, manualTimers(), DEFAULT_BOUNDS, NEVER));
    for (const source of sources) {
      const result = results.find(each => each.id === source.id);
      const calls = host.calls.filter(call => source.tools.includes(call.tool));
      const what = `round ${round}, source ${source.id}, ${JSON.stringify(query)}, ${JSON.stringify(source.abilities)}`;
      const lacksMode = query.mode !== null && source.abilities.modes[query.mode] === null;
      const lacksDates = !source.abilities.dates && (query.after !== null || query.before !== null);
      const tooLong = source.abilities.longestQuery !== null && query.query.length > source.abilities.longestQuery;
      if (lacksMode || lacksDates || tooLong) {
        assert.equal(calls.length, 0, `not called: ${what}`);
        assert.equal(result.status, 'not-applicable', what);
        if (lacksMode) assert.match(result.reason, new RegExp(`^it cannot search in mode ${query.mode}; it has `), what);
        else if (lacksDates) assert.equal(result.reason, 'it cannot narrow a search by date (after, before)', what);
        else assert.match(result.reason, /^its tool takes a query of at most \d+ UTF-16 units; this one has \d+$/, what);
        continue;
      }
      assert.equal(calls.length, 1, `called once: ${what}`);
      // What reaches the source's tool is what was chosen: the chosen mode under the source's own name, or the source's own mode.
      const expected = query.mode === null ? source.ownMode : source.abilities.modes[query.mode];
      assert.equal(calls[0].args.mode, expected, what);
      assert.equal(calls[0].args.query, query.query, what);
      assert.deepEqual([result.mode, result.modeChosen], [expected, query.mode !== null], what);
      if (generated.includes(source)) assert.deepEqual([calls[0].args.after, calls[0].args.before, calls[0].args.scope], [query.after, query.before, query.scope], what);
    }
  }
});

test('a source that says a query cannot be put to it is not called, with its reason', async () => {
  const sources = [scriptedSource('picky', { plan: () => ({ kind: 'not-applicable', reason: 'it takes no query on a Sunday' }) }), scriptedSource('other')];
  const host = scriptedHost({ picky_tool: answering('picky'), other_tool: answering('other') });
  const results = await finished(recall(sources, plainQuery(), host, manualTimers(), DEFAULT_BOUNDS, NEVER));
  assert.deepEqual(results[0], { id: 'picky', title: 'Title of picky', status: 'not-applicable', reason: 'it takes no query on a Sunday' });
  assert.deepEqual(host.calls.map(call => call.tool), ['other_tool']);
});

test('the three bounds have their defaults', () => {
  assert.deepEqual([LOCAL_SOURCE_BOUND_MS, REMOTE_SOURCE_BOUND_MS, CALL_BOUND_MS], [5_000, 15_000, 20_000]);
  assert.deepEqual(DEFAULT_BOUNDS, { localSourceMs: 5_000, remoteSourceMs: 15_000, callMs: 20_000 });
});

test('a slow source ends at its bound and not before, a local one before a remote one, and what completed is kept', async () => {
  const timers = manualTimers();
  const slowLocal = held(hitsOf('local', 1)), slowRemote = held(hitsOf('remote', 1));
  const sources = [scriptedSource('quick'), scriptedSource('local'), scriptedSource('remote', { place: 'remote' })];
  const host = scriptedHost({ quick_tool: answering('quick'), local_tool: slowLocal, remote_tool: slowRemote });
  let results = null;
  const call = recall(sources, plainQuery(), host, timers, DEFAULT_BOUNDS, NEVER).then(value => { results = value; });
  await timers.advance(LOCAL_SOURCE_BOUND_MS - 1);
  assert.equal(slowLocal.signal.aborted, false, 'the local source is still out one millisecond before its bound');
  await timers.advance(1);
  assert.equal(slowLocal.signal.aborted, true, 'its nested call is ended at its bound');
  assert.equal(slowRemote.signal.aborted, false);
  assert.equal(results, null, 'the call waits for the remote source');
  await timers.advance(REMOTE_SOURCE_BOUND_MS - LOCAL_SOURCE_BOUND_MS - 1);
  assert.equal(slowRemote.signal.aborted, false, 'the remote source is still out one millisecond before its bound');
  assert.equal(results, null);
  await timers.advance(1);
  await finished(call);
  assert.equal(slowRemote.signal.aborted, true);
  assert.deepEqual(statuses(results), { quick: 'answered', local: 'timed-out', remote: 'timed-out' });
  assert.equal(results[0].hits.length, 2, 'the hits of the source that answered are kept');
  assert.deepEqual([results[1].reason, results[1].durationMs], [`no answer within its ${LOCAL_SOURCE_BOUND_MS} ms`, LOCAL_SOURCE_BOUND_MS]);
  assert.deepEqual([results[2].reason, results[2].durationMs], [`no answer within its ${REMOTE_SOURCE_BOUND_MS} ms`, REMOTE_SOURCE_BOUND_MS]);
  assert.equal(timers.waiting(), 0, 'no timer is left behind');
  // An answer that comes after the bound changes nothing.
  slowLocal.release(); slowRemote.release();
  await settled();
  assert.deepEqual(statuses(results), { quick: 'answered', local: 'timed-out', remote: 'timed-out' });
  assert.deepEqual(host.calls.map(each => each.tool), ['quick_tool', 'local_tool', 'remote_tool'], 'nothing was called twice');
});

test('a source that answers one millisecond before its bound is kept', async () => {
  const timers = manualTimers();
  const slow = held(hitsOf('slow', 1));
  const host = scriptedHost({ slow_tool: slow });
  const call = recall([scriptedSource('slow')], plainQuery(), host, timers, DEFAULT_BOUNDS, NEVER);
  await timers.advance(LOCAL_SOURCE_BOUND_MS - 1);
  slow.release();
  const results = await finished(call);
  assert.deepEqual([results[0].status, results[0].durationMs, slow.signal.aborted], ['answered', LOCAL_SOURCE_BOUND_MS - 1, false]);
  assert.equal(timers.waiting(), 0);
});

test('an answer that comes after a bound is a timeout, also where the timer of the bound has not run yet', async () => {
  // The event loop was held past the bound, as by a source that blocks it: the clock is beyond the bound, the timer
  // has not been delivered, and the late answer is the first thing that runs.
  for (const [bounds, late, reason] of [
    [DEFAULT_BOUNDS, LOCAL_SOURCE_BOUND_MS + 100, `no answer within its ${LOCAL_SOURCE_BOUND_MS} ms`],
    [DEFAULT_BOUNDS, LOCAL_SOURCE_BOUND_MS, `no answer within its ${LOCAL_SOURCE_BOUND_MS} ms`],
    [{ localSourceMs: 900, remoteSourceMs: 900, callMs: 400 }, 450, 'no answer within the 400 ms of the whole call'],
  ]) {
    for (const answer of [hitsOf('slow', 1), { text: 'a late refusal', isError: true }, new Error('a late throw')]) {
      const timers = manualTimers();
      const slow = held(answer);
      const host = scriptedHost({ quick_tool: answering('quick'), slow_tool: slow });
      const call = recall([scriptedSource('quick'), scriptedSource('slow')], plainQuery(), host, timers, bounds, NEVER);
      await settled();
      timers.time = late;
      slow.release();
      const results = await finished(call);
      assert.deepEqual(statuses(results), { quick: 'answered', slow: 'timed-out' }, `${late} ms`);
      assert.deepEqual([results[1].reason, results[1].durationMs, slow.signal.aborted], [reason, late, true]);
      assert.equal(results[0].hits.length, 2, 'the hits of the source that answered in time are kept');
      assert.equal(timers.waiting(), 0);
    }
  }
});

test('a step of the time of day while a source is out does not time it out: the bounds are measured on the clock that does not step', async () => {
  for (const bounds of [DEFAULT_BOUNDS, { localSourceMs: 900, remoteSourceMs: 900, callMs: 400 }]) {
    const timers = manualTimers();
    const slow = held(hitsOf('slow', 1));
    const host = scriptedHost({ slow_tool: slow });
    const call = recall([scriptedSource('slow')], plainQuery(), host, timers, bounds, NEVER);
    await settled();
    // A time correction, or a virtual machine that was resumed: the time of day is more than every bound ahead, and 100 ms have passed.
    timers.dayOffset += CALL_BOUND_MS + 1_000;
    timers.time = 100;
    slow.release();
    const results = await finished(call);
    assert.deepEqual([results[0].status, results[0].durationMs, slow.signal.aborted], ['answered', 100, false]);
    assert.deepEqual(results[0].hits.map(hit => hit.what), ['slow hit 1'], 'the valid hit is kept');
    assert.equal(timers.waiting(), 0);
  }
});

test("a caller's signal that ends the call while the sources are being called leaves the rest uncalled", async () => {
  const timers = manualTimers();
  const caller = new AbortController();
  // The first source's call ends the caller's signal before it returns, as a handler of its start can in pi.
  const first = { signal: null, answer: (_args, signal) => { first.signal = signal; caller.abort(); return new Promise(() => {}); } };
  const host = scriptedHost({ a_tool: first, b_tool: held(hitsOf('b', 1)), c_tool: held(hitsOf('c', 1)) });
  const call = recall(['a', 'b', 'c'].map(id => scriptedSource(id)), plainQuery(), host, timers, DEFAULT_BOUNDS, caller.signal);
  await assert.rejects(finished(call), /^Error: recall was cancelled$/);
  assert.equal(first.signal.aborted, true, 'the nested call that was out is ended');
  assert.deepEqual(host.calls.map(each => each.tool), ['a_tool'], 'no source is called after the signal');
  assert.equal(timers.waiting(), 0, 'no timer is left behind');
});

test("the call's own bound ends every source that is still out, at that bound and not before", async () => {
  const timers = manualTimers();
  // A call whose bound is shorter than a source's: the defaults never meet this way, the mechanism is the same.
  const bounds = { localSourceMs: 900, remoteSourceMs: 900, callMs: 400 };
  const slow = held(hitsOf('slow', 1));
  const host = scriptedHost({ quick_tool: answering('quick'), slow_tool: slow });
  let results = null;
  const call = recall([scriptedSource('quick'), scriptedSource('slow')], plainQuery(), host, timers, bounds, NEVER).then(value => { results = value; });
  await timers.advance(399);
  assert.deepEqual([results, slow.signal.aborted], [null, false]);
  await timers.advance(1);
  await finished(call);
  assert.deepEqual(statuses(results), { quick: 'answered', slow: 'timed-out' });
  assert.deepEqual([results[1].reason, results[1].durationMs, slow.signal.aborted], ['no answer within the 400 ms of the whole call', 400, true]);
  assert.equal(timers.waiting(), 0);
});

test("the caller's signal ends every nested call and the call itself; nothing is called again", async () => {
  const timers = manualTimers();
  const first = held(hitsOf('a', 1)), second = held(hitsOf('b', 1));
  const host = scriptedHost({ a_tool: first, b_tool: second });
  const caller = new AbortController();
  const call = recall([scriptedSource('a'), scriptedSource('b', { place: 'remote' })], plainQuery(), host, timers, DEFAULT_BOUNDS, caller.signal);
  await timers.advance(100);
  assert.deepEqual([first.signal.aborted, second.signal.aborted], [false, false]);
  caller.abort();
  await assert.rejects(finished(call), /^Error: recall was cancelled$/);
  assert.deepEqual([first.signal.aborted, second.signal.aborted], [true, true]);
  assert.equal(timers.waiting(), 0, 'no timer is left behind');
  assert.equal(host.calls.length, 2);
  // A signal that is already aborted calls nothing.
  await assert.rejects(finished(recall([scriptedSource('a')], plainQuery(), host, timers, DEFAULT_BOUNDS, caller.signal)), /^Error: recall was cancelled$/);
  assert.equal(host.calls.length, 2);
});

test('every source is called at once, and each once', async () => {
  const timers = manualTimers();
  const tools = { a_tool: held(hitsOf('a', 1)), b_tool: held(hitsOf('b', 1)), c_tool: held(hitsOf('c', 1)) };
  const host = scriptedHost(tools);
  const call = recall(['a', 'b', 'c'].map(id => scriptedSource(id)), plainQuery(), host, timers, DEFAULT_BOUNDS, NEVER);
  await settled();
  assert.deepEqual(host.calls.map(each => each.tool), ['a_tool', 'b_tool', 'c_tool'], 'all three are out before any has answered');
  for (const tool of Object.values(tools)) tool.release();
  assert.deepEqual(statuses(await finished(call)), { a: 'answered', b: 'answered', c: 'answered' });
  assert.equal(host.calls.length, 3);
});

test("a source's failure is its own status, for each kind of failure, and the others' hits are kept", async () => {
  const timers = manualTimers();
  const long = 'x'.repeat(2000);
  const sources = ['error', 'thrown', 'unreadable', 'adapter', 'slow', 'empty', 'good'].map(id => scriptedSource(id));
  sources[3] = scriptedSource('adapter', { read: () => { throw new Error('the adapter broke'); } });
  const host = scriptedHost({
    error_tool: { answer: () => ({ text: `refused:\n  the index is ${long}`, isError: true }) },
    thrown_tool: { answer: () => { throw new Error('the pipeline threw'); } },
    unreadable_tool: { answer: () => `<html>\n<body>${long}` },
    adapter_tool: answering('adapter'),
    slow_tool: held(hitsOf('slow', 1)),
    empty_tool: { answer: () => '{"total":0,"hits":[],"partial":"a third of it is not indexed"}' },
    good_tool: answering('good'),
  });
  const call = recall(sources, plainQuery(), host, timers, DEFAULT_BOUNDS, NEVER);
  await timers.advance(LOCAL_SOURCE_BOUND_MS);
  const results = await finished(call);
  assert.deepEqual(statuses(results), { error: 'failed', thrown: 'failed', unreadable: 'failed', adapter: 'failed', slow: 'timed-out', empty: 'empty', good: 'answered' });
  const [error, thrown, unreadable, adapter, , empty, good] = results;
  assert.ok(error.reason.startsWith('refused: the index is xxx') && error.reason.endsWith('x…'), 'an error result is the reason, in one line');
  assert.equal(error.reason.length, REASON_MAX_CHARS, 'bounded');
  assert.equal(thrown.reason, 'the pipeline threw');
  assert.ok(unreadable.reason.startsWith('its answer could not be read; it begins: <html> <body>xxx'), unreadable.reason);
  assert.equal(unreadable.reason.length, 'its answer could not be read; it begins: '.length + UNREADABLE_BEGINNING_CHARS, 'the beginning of the raw answer, bounded');
  assert.equal(adapter.reason, 'the adapter broke');
  assert.deepEqual([empty.partial, empty.mode, empty.searched], ['a third of it is not indexed', 'own-default', 'everything of empty (project)']);
  assert.deepEqual(good.hits.map(hit => hit.what), ['good hit 1', 'good hit 2']);
  assert.deepEqual(good.hits[0].read, { tool: 'good_tool', args: { read: 'good hit 1' } });
  assert.equal(host.calls.length, 7, 'nothing is retried');
});

test('a source that returns more hits than were asked for is cut to what was asked', async () => {
  const host = scriptedHost({ many_tool: { answer: () => hitsOf('many', 9, 40) } });
  const results = await finished(recall([scriptedSource('many')], plainQuery({ limit: 4 }), host, manualTimers(), DEFAULT_BOUNDS, NEVER));
  assert.deepEqual([results[0].hits.length, results[0].total], [4, 40]);
});

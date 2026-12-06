// The statistics for the later pane: counts and times of what the calls came to, and no part of a query or a result.
import assert from 'node:assert/strict';
import test from 'node:test';
import { DEFAULT_BOUNDS } from '../src/call.ts';
import { NO_CALLS, RecallStatistics } from '../src/statistics.ts';
import { recallTool } from '../src/tool.ts';
import { SESSION_PROJECT, hitsOf, manualTimers, scriptedSource } from './fixtures.mjs';

const QUERY = 'UNIQUE_QUERY_MARKER';
const DAY = 1_800_000_000_000;
const zero = { 'answered': 0, 'empty': 0, 'failed': 0, 'timed-out': 0, 'unavailable': 0, 'not-installed': 0, 'not-applicable': 0 };

/** The tool over scripted sources, called as pi calls it: nested calls go to `answers`, by tool. */
function fixture(ids, answers) {
  const timers = manualTimers();
  const sources = ids.map(id => scriptedSource(id));
  const statistics = new RecallStatistics(ids);
  const registered = () => Object.keys(answers).map(name => ({ name, exposure: 'direct' }));
  const tool = recallTool({ getAllTools: registered, getActiveTools: () => Object.keys(answers) }, { sources, timers, bounds: DEFAULT_BOUNDS, statistics, project: () => SESSION_PROJECT });
  const ctx = { executeTool: async (name, args) => {
    const answer = await answers[name](args);
    return typeof answer === 'string' ? { isError: false, result: { content: [{ type: 'text', text: answer }] } } : { isError: true, result: { content: [{ type: 'text', text: answer.error }] } };
  } };
  return { timers, statistics, call: params => tool.execute('call', params, undefined, undefined, ctx) };
}

test('the statistics count what each call came to for each source, its hits, and the time and duration of the last', async () => {
  let failing = false;
  const f = fixture(['steady', 'moody', 'absent'], {
    steady_tool: async () => { await f.timers.advance(40); return hitsOf('steady', 2, 9); },
    moody_tool: async () => failing ? { error: `SECRET_REASON about ${QUERY}` } : '{"total":0,"hits":[]}',
  });
  assert.deepEqual(NO_CALLS, zero);
  assert.deepEqual(f.statistics.snapshot(), ['steady', 'moody', 'absent'].map(id => ({ id, calls: zero, hits: 0, last: null })), 'nothing before the first call');
  // The time of the last call is the time of day; its duration is measured on the other clock.
  f.timers.dayOffset = DAY;
  f.timers.time = 1_000;
  await f.call({ query: QUERY });
  failing = true;
  f.timers.time = 5_000;
  await f.call({ query: QUERY, limit: 1 });
  await f.call({ query: QUERY, sources: ['moody'] });
  assert.deepEqual(f.statistics.snapshot(), [
    { id: 'steady', calls: { ...zero, answered: 2 }, hits: 3, last: { status: 'answered', at: DAY + 5_040, durationMs: 40 } },
    { id: 'moody', calls: { ...zero, empty: 1, failed: 2 }, hits: 0, last: { status: 'failed', at: DAY + 5_040, durationMs: 0 } },
    { id: 'absent', calls: { ...zero, 'not-installed': 2 }, hits: 0, last: { status: 'not-installed', at: DAY + 5_040, durationMs: null } },
  ]);
});

test('the statistics hold no part of a query, of a reason or of a hit', async () => {
  const f = fixture(['one', 'two'], {
    one_tool: async () => JSON.stringify({ total: 1, hits: [{ what: 'SECRET_TITLE', excerpt: 'SECRET_EXCERPT' }] }),
    two_tool: async () => ({ error: 'SECRET_REASON' }),
  });
  const result = await f.call({ query: QUERY, mode: 'literal', after: '2026-12-01', scope: 'all' });
  assert.match(result.content[0].text, /SECRET_TITLE[^]*SECRET_EXCERPT[^]*SECRET_REASON/, 'the answer has them');
  const kept = JSON.stringify(f.statistics.snapshot());
  for (const part of [QUERY, 'SECRET', 'literal', '2026-12-01', 'own-']) assert.equal(kept.includes(part), false, part);
  // Everything a statistic holds is its source's id, counts by status, and numbers.
  for (const source of f.statistics.snapshot()) {
    assert.deepEqual(Object.keys(source).sort(), ['calls', 'hits', 'id', 'last']);
    assert.deepEqual(Object.keys(source.calls).sort(), Object.keys(NO_CALLS).sort());
    assert.deepEqual(Object.keys(source.last).sort(), ['at', 'durationMs', 'status']);
  }
});

test('a call that is refused for its arguments is no call of any source', async () => {
  const f = fixture(['one'], { one_tool: async () => hitsOf('one', 1) });
  await assert.rejects(f.call({ query: QUERY, sources: ['nowhere'] }));
  assert.deepEqual(f.statistics.snapshot(), [{ id: 'one', calls: zero, hits: 0, last: null }]);
});

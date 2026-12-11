// The tool as a model and pi see it: its arguments and their refusals, the tools it says it reaches, what it is
// registered as, and that registering it is all the extension does.
import assert from 'node:assert/strict';
import test from 'node:test';
import register, { registerRecallWith } from '../index.ts';
import { Check } from 'typebox/value';
import { PONY_CHANNEL } from '@ponygirls/pi-ui';
import { DEFAULT_BOUNDS } from '../src/call.ts';
import { RECALL_COMMAND } from '../src/pane-command.ts';
import { RECALL_MODES, RECALL_SCOPES } from '../src/source.ts';
import { SOURCES } from '../src/sources.ts';
import { RecallStatistics } from '../src/statistics.ts';
import { DEFAULT_LIMIT, MAX_LIMIT, RECALL_TOOL, queryOf, recallTool } from '../src/tool.ts';
import { SESSION_PROJECT, hitsOf, manualTimers, scriptedSource } from './fixtures.mjs';

const sources = ['a', 'b'].map(id => scriptedSource(id));
/** The tool over two scripted sources; `seen` lists the nested calls. */
function fixture() {
  const seen = [];
  const pi = { getAllTools: () => [{ name: 'a_tool', exposure: 'direct' }, { name: 'b_tool', exposure: 'deferred' }], getActiveTools: () => ['a_tool'] };
  const tool = recallTool(pi, { sources, timers: manualTimers(), bounds: DEFAULT_BOUNDS, statistics: new RecallStatistics(['a', 'b']), project: () => SESSION_PROJECT });
  const ctx = { executeTool: async (name, args, options) => { seen.push({ name, args, options }); return { isError: false, result: { content: [{ type: 'text', text: hitsOf(name, 1) }] } }; } };
  return { tool, seen, call: (params, signal) => tool.execute('call', params, signal, undefined, ctx) };
}

test('a query with nothing chosen: the project, no dates, no mode, the default number of hits a source, every source', () => {
  assert.deepEqual(queryOf({ query: 'gateway' }, sources), { query: 'gateway', sources: null, scope: 'project', after: null, before: null, mode: null, limit: DEFAULT_LIMIT });
  // A null is an argument left out.
  assert.deepEqual(queryOf({ query: 'gateway', sources: null, scope: null, after: null, before: null, mode: null, limit: null }, sources), queryOf({ query: 'gateway' }, sources));
  assert.deepEqual(queryOf({ query: 'gateway', sources: ['b'], scope: 'all', after: '2026-12-01', before: '2026-12-06T10:00:00+01:00', mode: 'literal', limit: MAX_LIMIT }, sources),
    { query: 'gateway', sources: ['b'], scope: 'all', after: '2026-12-01', before: '2026-12-06T10:00:00+01:00', mode: 'literal', limit: MAX_LIMIT });
});

test('what is wrong with a call refuses it, and an unknown source id names the known ones', async () => {
  const f = fixture();
  const refused = [
    [{ query: 'q', sources: ['a', 'haystack', 'nowhere'] }, /^Error: Unknown source "haystack", "nowhere"; the sources are: a, b$/],
    [{ query: 'q', sources: [] }, /^Error: sources must name at least one of: a, b$/],
    [{ query: '  \n' }, /^Error: query must hold something to look for$/],
    [{ query: 'q', scope: 'world' }, new RegExp(`^Error: scope must be one of: ${RECALL_SCOPES.join(', ')}$`)],
    [{ query: 'q', mode: 'words' }, new RegExp(`^Error: mode must be one of: ${RECALL_MODES.join(', ')}$`)],
    [{ query: 'q', limit: 0 }, new RegExp(`^Error: limit must be a whole number from 1 to ${MAX_LIMIT}$`)],
    [{ query: 'q', limit: MAX_LIMIT + 1 }, new RegExp(`^Error: limit must be a whole number from 1 to ${MAX_LIMIT}$`)],
    [{ query: 'q', after: 'yesterday' }, /^Error: after must be a date as YYYY-MM-DD, or a date and time with its zone as 2026-12-06T10:00:00Z$/],
    [{ query: 'q', before: '2026-13-41' }, /^Error: before must be a date as /],
    [{ query: 'q', after: '2026-02-31' }, /^Error: after must be a date as /],
    [{ query: 'q', after: '2026-02-31T00:00:00Z' }, /^Error: after must be a date as /],
    [{ query: 'q', before: '2026-02-30T10:00:00+01:00' }, /^Error: before must be a date as /],
    [{ query: 'q', before: '2025-02-29' }, /^Error: before must be a date as /],
    [{ query: 'q', after: '2026-04-31T10:00:00Z' }, /^Error: after must be a date as /],
    [{ query: 'q', before: '2026-12-06T10:00:00' }, /^Error: before must be a date as /],
  ];
  for (const [params, message] of refused) await assert.rejects(f.call(params), message, JSON.stringify(params));
  assert.deepEqual(f.seen, [], 'a refused call asks no source');
});

test('a call asks each source through executeTool with its own signal, and answers with the text and the same values', async () => {
  const f = fixture();
  const result = await f.call({ query: 'gateway', limit: 2 });
  assert.deepEqual(f.seen.map(each => [each.name, each.args.query, each.args.limit]), [['a_tool', 'gateway', 2], ['b_tool', 'gateway', 2]]);
  assert.ok(f.seen.every(each => each.options.signal instanceof AbortSignal));
  assert.notEqual(f.seen[0].options.signal, f.seen[1].options.signal);
  assert.deepEqual(result.details.groups.map(group => [group.id, group.hits.map(hit => hit.what)]), [['a', ['a_tool hit 1']], ['b', ['b_tool hit 1']]]);
  assert.equal(result.content.length, 1);
  for (const group of result.details.groups) for (const hit of group.hits) assert.ok(result.content[0].text.includes(`read: ${hit.read.tool} ${JSON.stringify(hit.read.args)}`));
  assert.equal(result.isError, undefined, 'a call is no error');
});

test('the tool is named recall, reads only, and names the tools a call may reach', () => {
  const tool = recallTool({ getAllTools: () => [], getActiveTools: () => [] }, { sources: SOURCES, timers: manualTimers(), bounds: DEFAULT_BOUNDS, statistics: new RecallStatistics([]) });
  assert.equal(tool.name, 'recall');
  assert.deepEqual(tool.annotations, { readOnlyHint: true, destructiveHint: false, idempotentHint: true, openWorldHint: false });
  // What a search may reach, of sources of the test's own, one of them with two tools: every tool of every source, or of the sources it names.
  const reaching = recallTool({ getAllTools: () => [], getActiveTools: () => [] }, { sources: [scriptedSource('a'), scriptedSource('b', { tools: ['b_tool', 'b_other'] })], timers: manualTimers(), bounds: DEFAULT_BOUNDS, statistics: new RecallStatistics([]) });
  assert.deepEqual(reaching.reachesTools({ query: 'q' }), ['a_tool', 'b_tool', 'b_other']);
  assert.deepEqual(reaching.reachesTools({ query: 'q', sources: null }), ['a_tool', 'b_tool', 'b_other']);
  assert.deepEqual(reaching.reachesTools({ query: 'q', sources: ['b'] }), ['b_tool', 'b_other']);
  assert.deepEqual(reaching.reachesTools({ query: 'q', sources: ['b', 'nowhere'] }), ['b_tool', 'b_other']);
  // The schema takes no argument that it does not name.
  assert.deepEqual([Check(tool.parameters, { query: 'q' }), Check(tool.parameters, { query: 'q', querry: 'q' })], [true, false]);
  // Neither is required by the schema: a call has exactly one of query and read, which the tool holds it to.
  assert.deepEqual(tool.parameters.required ?? [], []);
});

test('the texts a model reads name every source, every status and every mode that the code has', () => {
  const tool = recallTool({ getAllTools: () => [], getActiveTools: () => [] }, { sources: SOURCES, timers: manualTimers(), bounds: DEFAULT_BOUNDS, statistics: new RecallStatistics([]) });
  for (const source of SOURCES) assert.ok(tool.description.includes(`${source.id} (${source.holds})`), source.id);
  for (const status of ['"empty"', 'failed', 'timed out', 'unavailable', 'not installed', 'not applicable to this query']) assert.ok(tool.description.includes(status), status);
  // The numbers that the text of limit names are the default and the most.
  assert.deepEqual(tool.parameters.properties.limit.description.match(/\d+/g).map(Number).sort((a, b) => a - b), [DEFAULT_LIMIT, MAX_LIMIT].sort((a, b) => a - b));
  // What each source can apply is in the texts as it is in the code: of two sources that differ in it, each is named where it can and nowhere else.
  const none = { lexical: null, semantic: null, hybrid: null, literal: null };
  const able = [scriptedSource('kestrel', { abilities: { modes: { ...none, lexical: 'w', literal: 'x' }, project: true, dates: false, longestQuery: null } }),
    scriptedSource('osprey', { abilities: { modes: { ...none, lexical: 'w', hybrid: 'h' }, project: false, dates: true, longestQuery: null } })];
  const { properties } = recallTool({ getAllTools: () => [], getActiveTools: () => [] }, { sources: able, timers: manualTimers(), bounds: DEFAULT_BOUNDS, statistics: new RecallStatistics([]) }).parameters;
  const named = text => able.map(source => source.id).filter(id => text.includes(id));
  assert.deepEqual([named(properties.sources.description), named(properties.scope.description), named(properties.after.description)], [['kestrel', 'osprey'], ['kestrel'], ['osprey']]);
  // A mode is followed by what it means and the sources that have it, in brackets; no source has the mode semantic.
  for (const [mode, having] of [['lexical', ['kestrel', 'osprey']], ['semantic', []], ['hybrid', ['osprey']], ['literal', ['kestrel']]]) {
    assert.deepEqual(named(new RegExp(`\\b${mode} \\(([^)]*)\\)`).exec(properties.mode.description)[1]), having, mode);
  }
  const scripted = recallTool({ getAllTools: () => [], getActiveTools: () => [] }, { sources, timers: manualTimers(), bounds: DEFAULT_BOUNDS, statistics: new RecallStatistics([]) });
  assert.ok(scripted.parameters.properties.after.description.endsWith('those that can: a, b'));
});

test('registering the extension registers the one tool, the command of its pane and the entry of the overview, and does nothing else', () => {
  const registered = [], commands = [], channels = [];
  // Any other member of pi than these throws: no handler, no event, nothing read.
  const pi = new Proxy({ registerTool: tool => registered.push(tool), registerCommand: name => commands.push(name), events: { on: channel => { channels.push(channel); return () => {}; } } }, { get(target, name) {
    if (name in target) return target[name];
    throw new Error(`the extension reached for pi.${String(name)}`);
  } });
  register(pi);
  assert.deepEqual(registered.map(tool => tool.name), [RECALL_TOOL]);
  assert.deepEqual([commands, channels], [[RECALL_COMMAND], [PONY_CHANNEL]]);
  registerRecallWith(pi, { sources, timers: manualTimers(), bounds: DEFAULT_BOUNDS, statistics: new RecallStatistics(['a', 'b']) });
  assert.equal(registered.length, 2);
});

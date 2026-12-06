// The tool as a model and pi see it: its arguments and their refusals, the tools it says it reaches, what it is
// registered as, and that registering it is all the extension does.
import assert from 'node:assert/strict';
import test from 'node:test';
import register, { registerRecallWith } from '../index.ts';
import { DEFAULT_BOUNDS } from '../src/call.ts';
import { ARCHIVE_TOOL } from '../src/archive.ts';
import { HISTORIAN_TOOL } from '../src/historian.ts';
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

test('a query with nothing chosen: the project, no dates, no mode, three hits a source, every source', () => {
  assert.deepEqual(queryOf({ query: 'gateway' }, sources), { query: 'gateway', sources: null, scope: 'project', after: null, before: null, mode: null, limit: DEFAULT_LIMIT });
  assert.equal(DEFAULT_LIMIT, 3);
  // A null is an argument left out.
  assert.deepEqual(queryOf({ query: 'gateway', sources: null, scope: null, after: null, before: null, mode: null, limit: null }, sources), queryOf({ query: 'gateway' }, sources));
  assert.deepEqual(queryOf({ query: 'gateway', sources: ['b'], scope: 'all', after: '2026-12-01', before: '2026-12-06T10:00:00+01:00', mode: 'literal', limit: MAX_LIMIT }, sources),
    { query: 'gateway', sources: ['b'], scope: 'all', after: '2026-12-01', before: '2026-12-06T10:00:00+01:00', mode: 'literal', limit: 10 });
});

test('what is wrong with a call refuses it, and an unknown source id names the known ones', async () => {
  const f = fixture();
  const refused = [
    [{ query: 'q', sources: ['a', 'haystack', 'nowhere'] }, /^Error: Unknown source "haystack", "nowhere"; the sources are: a, b$/],
    [{ query: 'q', sources: [] }, /^Error: sources must name at least one of: a, b$/],
    // A query of nothing is no query: the call then has neither of the two things one call can ask for.
    [{ query: '  \n' }, /^Error: recall takes either query, to search, or read, to read a hit: this call has neither$/],
    [{ query: 'q', scope: 'world' }, /^Error: scope must be one of: project, all$/],
    [{ query: 'q', mode: 'words' }, /^Error: mode must be one of: lexical, semantic, hybrid, literal$/],
    [{ query: 'q', limit: 0 }, /^Error: limit must be a whole number from 1 to 10$/],
    [{ query: 'q', limit: 11 }, /^Error: limit must be a whole number from 1 to 10$/],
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

test('the tool is declared to the model only, reads only, and names the tools a call may reach', () => {
  const tool = recallTool({ getAllTools: () => [], getActiveTools: () => [] }, { sources: SOURCES, timers: manualTimers(), bounds: DEFAULT_BOUNDS, statistics: new RecallStatistics([]) });
  assert.equal(tool.name, RECALL_TOOL);
  assert.equal(tool.name, 'recall');
  assert.equal(tool.exposure, 'model-only');
  assert.deepEqual(tool.annotations, { readOnlyHint: true, destructiveHint: false, idempotentHint: true, openWorldHint: false });
  const every = ['mcp__haystack__retrieve', 'mcp__haystack__get', HISTORIAN_TOOL, 'session_recall', 'mcp__chronicle__search_sessions', 'mcp__chronicle__read_message_context', ARCHIVE_TOOL, 'mcp__manure__search', 'mcp__manure__get_artifact', 'blabber'];
  assert.deepEqual(tool.reachesTools({ query: 'q' }), every);
  assert.deepEqual(tool.reachesTools({ query: 'q', sources: null }), every);
  assert.deepEqual(tool.reachesTools({ query: 'q', sources: ['archive'] }), [ARCHIVE_TOOL]);
  assert.deepEqual(tool.reachesTools({ query: 'q', sources: ['archive', 'nowhere'] }), [ARCHIVE_TOOL]);
  assert.equal(tool.parameters.additionalProperties, false);
  assert.deepEqual(Object.keys(tool.parameters.properties), ['query', 'read', 'sources', 'scope', 'after', 'before', 'mode', 'limit']);
  // Neither is required by the schema: a call has exactly one of query and read, which the tool holds it to.
  assert.deepEqual(tool.parameters.required ?? [], []);
});

test('the texts a model reads name every source, every status and every mode that the code has', () => {
  const tool = recallTool({ getAllTools: () => [], getActiveTools: () => [] }, { sources: SOURCES, timers: manualTimers(), bounds: DEFAULT_BOUNDS, statistics: new RecallStatistics([]) });
  for (const source of SOURCES) assert.ok(tool.description.includes(`${source.id} (${source.holds})`), source.id);
  for (const status of ['"empty"', 'failed', 'timed out', 'unavailable', 'not installed', 'not applicable to this query']) assert.ok(tool.description.includes(status), status);
  // Where an answer names a source without hits, as the layout has it.
  assert.ok(tool.description.includes(' A source that failed or timed out is named first, before the groups; the others without hits are listed after the groups, each with its status. Only "empty" means that it was searched and found nothing, '));
  const { properties } = tool.parameters;
  assert.equal(properties.sources.description, 'Ask only these sources, of: haystack, historian, sessions, chronicle, archive, manure, blabber (default: every one)');
  // What each source can apply is in the texts as it is in the code: a mode or a date that no source has says so.
  assert.equal(properties.mode.description, 'One of, with the sources that have it: lexical (by words; haystack, historian, sessions, chronicle, archive, manure, blabber), semantic (by meaning; haystack, chronicle, manure, blabber), ' +
    "hybrid (by words and meaning; haystack, historian, chronicle, manure, blabber), literal (the exact text; historian, sessions, archive). A source without the chosen mode is not searched. Default: each source's own mode, named in its heading");
  assert.ok(properties.after.description.endsWith('A source that cannot apply a date is not searched; those that can: sessions, chronicle'));
  assert.equal(properties.scope.description, 'project (default) or all: applied by the sources that know a project (haystack, sessions, chronicle, manure); every heading says what was searched');
  assert.equal(properties.limit.description, 'Hits a source (default 3, at most 10)');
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
  assert.deepEqual(registered.map(tool => [tool.name, tool.exposure]), [['recall', 'model-only']]);
  assert.deepEqual([commands, channels], [['recall'], ['ponygirls-pony:entries-v1']]);
  registerRecallWith(pi, { sources, timers: manualTimers(), bounds: DEFAULT_BOUNDS, statistics: new RecallStatistics(['a', 'b']) });
  assert.equal(registered.length, 2);
});

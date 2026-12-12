// recall in real Pi with the three real extensions and a scripted model: one call reaches both local sources through
// the session's own tool pipeline, a withdrawn or absent source is reported as such, a hook sees and can refuse the
// nested calls, and a session that never calls recall gets nothing from the extension but the tool.
import assert from 'node:assert/strict';
import test from 'node:test';
import { existsSync, readdirSync } from 'node:fs';
import { join } from 'node:path';
import { ARCHIVE, ARCHIVE_TOOL } from '../src/archive.ts';
import { HISTORIAN, HISTORIAN_TOOL } from '../src/historian.ts';
import { RECALL_COMMAND } from '../src/pane-command.ts';
import { SOURCES } from '../src/sources.ts';
import { RECALL_TOOL } from '../src/tool.ts';
import { RECALL_FIRST_LINE, SILENT_HEADING } from '../src/answer.ts';
import { ARCHIVED_NOTES, EXTENSION_NAMES, archivableHistory, archive, journalOf, realSession } from './fixtures.mjs';

// No call here names its sources: each is put to every source of the list, and a session of these tests has no MCP server, no Blabber extension and no session index.
const recallCall = (id, args) => ({ id, name: RECALL_TOOL, arguments: args });
/**
 * The sources without hits of a call as it must have them, in the order of the list, each with its status: a source
 * that such a session does not have is not installed; the two local ones as `local` says, and not there where it says nothing.
 */
const silentWith = (local = {}) => SOURCES.flatMap(source => source !== HISTORIAN && source !== ARCHIVE ? [[source.id, 'not-installed']] : local[source.id] === undefined ? [] : [[source.id, local[source.id]]]);
const statuses = message => message.details.silent.map(source => [source.id, source.status]);
const reasonOf = (message, source) => message.details.silent.find(each => each.id === source.id).reason;
/** The sources that are not installed whose reason does not name the tool that is not registered: the first of the source's tools. */
const withoutItsTool = message => message.details.silent.filter(each => each.status === 'not-installed' && !each.reason.includes(SOURCES.find(source => source.id === each.id).tools[0])).map(each => each.id);
/** The lines of the sources without hits, with which the text of an answer ends, under their heading: of each, in its order, whether its line names it and ends with its reason. */
const listed = message => {
  const text = message.content[0].text, from = text.lastIndexOf(`\n${SILENT_HEADING}\n`);
  assert.ok(from > 0 && text.endsWith('\n'), text);
  const lines = text.slice(from + SILENT_HEADING.length + 2, -1).split('\n');
  return lines.map((line, index) => { const source = message.details.silent[index]; return source !== undefined && line.includes(`(${source.id})`) && line.endsWith(`; ${source.reason}`) ? source.id : line; });
};
const journalWithAnEpisode = t => (agentDir, cwd) => journalOf(t, agentDir, cwd).begin('an-earlier-session', 'Gateway restart', ['The KESTREL gateway was restarted at noon', 'The restart cleared the queue']);

test('real Pi: one recall reaches the Historian and the context archive, and a tool_call handler sees the nested calls with their parent', { timeout: 60000 }, async t => {
  const f = await realSession(t, { history: archivableHistory, prepare: journalWithAnEpisode(t) });
  await archive(f);
  const [message] = await f.turn([recallCall('one', { query: 'kestrel gateway', limit: 1 })]);
  assert.equal(message.isError, false, message.content[0].text);
  const text = message.content[0].text;
  // Both answered, each in its own mode, with what it counts and the one hit that was asked for: the Historian's episode, then a note of the archive.
  assert.deepEqual(message.details.groups.map(group => [group.id, group.total, group.mode, group.modeChosen, group.hits.length]), [[HISTORIAN.id, 1, HISTORIAN.ownMode, false, 1], [ARCHIVE.id, ARCHIVED_NOTES, ARCHIVE.ownMode, false, 1]]);
  const [episode, note] = ['Gateway restart', 'KESTREL-'].map(own => text.indexOf(own));
  assert.ok(text.startsWith(`${RECALL_FIRST_LINE}\n\n## `) && episode > 0 && note > episode, text);
  // The sources that this session does not have are named after the hits, each with its status and the tool it lacks.
  assert.deepEqual([statuses(message), withoutItsTool(message)], [silentWith(), []]);
  assert.deepEqual(listed(message), silentWith().map(([id]) => id));
  assert.ok(text.indexOf(`\n${SILENT_HEADING}\n`) > note, text);
  // The model's call and the two calls it made, as a handler of another extension sees them.
  assert.deepEqual(f.seen.filter(call => call.tool !== 'bash').map(call => [call.tool, call.id, call.parent]), [
    [RECALL_TOOL, 'one', undefined], [HISTORIAN_TOOL, 'one/1', 'one'], [ARCHIVE_TOOL, 'one/2', 'one'],
  ]);
  // Pi's own record of the nested calls on the result: no transcript entry of their own.
  assert.deepEqual(message.nestedCalls.calls.map(call => [call.name, call.status]), [[HISTORIAN_TOOL, 'ok'], [ARCHIVE_TOOL, 'ok']]);
  const results = f.manager.getBranch().filter(entry => entry.type === 'message' && entry.message.role === 'toolResult' && entry.message.toolCallId.startsWith('one'));
  assert.deepEqual(results.map(entry => entry.message.toolName), [RECALL_TOOL]);
  // What the model is told of the tool.
  const declared = f.declared.at(-1).find(tool => tool.name === RECALL_TOOL);
  assert.deepEqual(SOURCES.filter(source => !declared.description.includes(`${source.id} (${source.holds})`)), []);
  assert.deepEqual(Object.keys(declared.parameters.properties), ['query', 'read', 'sources', 'scope', 'after', 'before', 'mode', 'limit']);
  assert.deepEqual(f.errors, []);
});

test('real Pi: a source whose tool is withdrawn is unavailable with the reason, one that is not loaded is not installed, and neither is called', { timeout: 60000 }, async t => {
  // The Historian is off by default and this project's journal has no episode: its tool is registered and hidden.
  const f = await realSession(t, { history: archivableHistory });
  await archive(f);
  const [withdrawn] = await f.turn([recallCall('withdrawn', { query: 'kestrel gateway', limit: 1 })]);
  assert.deepEqual(withdrawn.details.groups.map(group => group.id), [ARCHIVE.id], 'the archive still answers');
  assert.deepEqual([statuses(withdrawn), withoutItsTool(withdrawn)], [silentWith({ historian: 'unavailable' }), []]);
  // The reason of the one that is withdrawn names its tool and says when its extension offers it.
  assert.deepEqual([HISTORIAN_TOOL, HISTORIAN.offered].filter(part => !reasonOf(withdrawn, HISTORIAN).includes(part)), []);
  assert.deepEqual(listed(withdrawn), silentWith({ historian: 'unavailable' }).map(([id]) => id));
  assert.deepEqual(f.seen.filter(call => call.parent === 'withdrawn').map(call => call.tool), [ARCHIVE_TOOL]);
  assert.deepEqual(f.errors, []);

  // A session without the Historian's extension, with the archive off and nothing archived on the branch.
  const bare = await realSession(t, { extensions: EXTENSION_NAMES.filter(name => name !== 'ponygirls-historian') });
  await bare.session.prompt('/context-archive off');
  const [nothing] = await bare.turn([recallCall('nothing', { query: 'kestrel gateway' })]);
  assert.equal(nothing.isError, false, 'a call that reaches no source is still an answer');
  // No group: every source is listed, the Historian as not installed and the archive as unavailable, with when its extension offers its tool.
  assert.deepEqual([nothing.details.groups, statuses(nothing), withoutItsTool(nothing)], [[], silentWith({ historian: 'not-installed', archive: 'unavailable' }), []]);
  assert.deepEqual([ARCHIVE_TOOL, ARCHIVE.offered].filter(part => !reasonOf(nothing, ARCHIVE).includes(part)), []);
  assert.ok(nothing.content[0].text.startsWith(`${RECALL_FIRST_LINE}\n\n${SILENT_HEADING}\n`), nothing.content[0].text);
  assert.deepEqual(listed(nothing), SOURCES.map(source => source.id));
  assert.deepEqual(bare.seen.filter(call => call.parent !== undefined), [], 'nothing was called');
  assert.equal(nothing.nestedCalls, undefined);
  assert.deepEqual(bare.errors, []);
});

test('real Pi: a hook that refuses a nested call fails that source alone, and a tool left out of the active tools is not called', { timeout: 60000 }, async t => {
  const f = await realSession(t, { history: archivableHistory, prepare: journalWithAnEpisode(t),
    onToolCall: event => event.toolName === HISTORIAN_TOOL && event.parentToolCallId !== undefined ? { block: true, reason: 'journal reads are not approved here' } : undefined });
  await archive(f);
  const [blocked] = await f.turn([recallCall('blocked', { query: 'kestrel gateway', limit: 1 })]);
  assert.deepEqual(blocked.details.groups.map(group => [group.id, group.hits.length]), [[ARCHIVE.id, 1]]);
  assert.deepEqual([statuses(blocked), reasonOf(blocked, HISTORIAN)], [silentWith({ historian: 'failed' }), 'journal reads are not approved here']);
  // Pi lets a tool call a direct tool only while it is active.
  f.session.setActiveToolsByName(f.session.getActiveToolNames().filter(name => name !== ARCHIVE_TOOL));
  const [inactive] = await f.turn([recallCall('inactive', { query: 'kestrel gateway', limit: 1 })]);
  assert.deepEqual([statuses(inactive), reasonOf(inactive, HISTORIAN), reasonOf(inactive, ARCHIVE)], [silentWith({ historian: 'failed', archive: 'unavailable' }), 'journal reads are not approved here',
    `its tool ${ARCHIVE_TOOL} is registered but not active in this session, so no tool can call it`]);
  assert.deepEqual(f.seen.filter(call => call.parent === 'inactive').map(call => call.tool), [HISTORIAN_TOOL]);
  assert.deepEqual(f.errors, []);
});

test('real Pi: in a session that never calls recall the extension has registered the tool and the command of its pane, and done nothing else', { timeout: 60000 }, async t => {
  const f = await realSession(t, { history: archivableHistory, prepare: journalWithAnEpisode(t) });
  const extension = f.loader.getExtensions().extensions.find(each => each.path.endsWith('ponygirls-recall'));
  assert.deepEqual([...extension.tools.keys()], [RECALL_TOOL]);
  assert.deepEqual([...extension.commands.keys()], [RECALL_COMMAND]);
  assert.deepEqual([extension.handlers.size, extension.flags.size, extension.shortcuts.size, extension.messageRenderers.size], [0, 0, 0, 0],
    'no handler of any event, no flag, no shortcut, no renderer');
  await archive(f);
  const [read] = await f.turn([{ id: 'own', name: HISTORIAN_TOOL, arguments: { action: 'list' } }]);
  assert.equal(read.isError, false, "a source's own tool works as before");
  assert.ok(f.declared.every(tools => tools.some(tool => tool.name === RECALL_TOOL)), 'the tool is declared');
  assert.deepEqual(f.seen.filter(call => call.tool === RECALL_TOOL || call.parent !== undefined), [], 'no call of recall and no nested call');
  // Nothing of the extension is on disk: the agent directory holds what the other two extensions keep.
  const kept = readdirSync(f.agentDir).sort();
  assert.ok(kept.every(name => !name.includes('recall')), kept.join(', '));
  assert.equal(existsSync(join(f.directory, 'project', '.pi')), false);
  assert.deepEqual(f.errors, []);
});

test('real Pi: no tool can call recall, so a call of it can never reach itself', { timeout: 60000 }, async t => {
  // A tool of another extension that tries, as a codemode script would.
  const prober = pi => pi.registerTool({ name: 'probe', label: 'Probe', description: 'Calls recall from a tool', parameters: { type: 'object', properties: {} },
    async execute(_id, _params, _signal, _onUpdate, ctx) {
      const outcome = await ctx.executeTool(RECALL_TOOL, { query: 'kestrel gateway' });
      return { content: [{ type: 'text', text: JSON.stringify({ isError: outcome.isError, callable: ctx.tools.some(tool => tool.name === RECALL_TOOL) }) }], details: undefined };
    } });
  const f = await realSession(t, { prepare: journalWithAnEpisode(t), beside: [prober] });
  const [probe] = await f.turn([{ id: 'probe', name: 'probe', arguments: {} }]);
  assert.deepEqual(JSON.parse(probe.content[0].text), { isError: true, callable: false });
  assert.deepEqual(f.seen.filter(call => call.tool === HISTORIAN_TOOL || call.tool === ARCHIVE_TOOL), [], 'and no source was asked');
  assert.deepEqual(f.errors, []);
});

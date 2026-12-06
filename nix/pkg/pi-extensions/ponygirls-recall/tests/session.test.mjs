// recall in real Pi with the three real extensions and a scripted model: one call reaches both local sources through
// the session's own tool pipeline, a withdrawn or absent source is reported as such, a hook sees and can refuse the
// nested calls, and a session that never calls recall gets nothing from the extension but the tool.
import assert from 'node:assert/strict';
import test from 'node:test';
import { existsSync, readdirSync } from 'node:fs';
import { join } from 'node:path';
import { ARCHIVE_TOOL } from '../src/archive.ts';
import { HISTORIAN_TOOL } from '../src/historian.ts';
import { RECALL_TOOL } from '../src/tool.ts';
import { RECALL_FIRST_LINE } from '../src/answer.ts';
import { EXTENSION_NAMES, archivableHistory, archive, journalOf, realSession } from './fixtures.mjs';

// No call here names its sources: each is put to every source of the list, and a session of these tests has no MCP server, no Blabber extension and no session index.
const recallCall = (id, args) => ({ id, name: RECALL_TOOL, arguments: args });
const unregistered = (server, tool) => `its tool mcp__${server}__${tool} is not registered in this session: no MCP server ${server} is configured, or it has not connected in this session (/mcp shows which)`;
/** The sources that a session without the MCP servers, Blabber's extension and the session index does not have, in the order of the list. */
const REMOTE_SILENT = [
  { id: 'haystack', title: 'Haystack', status: 'not-installed', reason: unregistered('haystack', 'retrieve') },
  { id: 'sessions', title: 'Session index', status: 'not-installed', reason: 'its tool session_recall is not registered in this session' },
  { id: 'chronicle', title: 'Chronicle', status: 'not-installed', reason: unregistered('chronicle', 'search_sessions') },
  { id: 'manure', title: 'Manure', status: 'not-installed', reason: unregistered('manure', 'search') },
  // A tool that is no MCP server's is not registered, and no more is said.
  { id: 'blabber', title: 'Blabber', status: 'not-installed', reason: 'its tool blabber is not registered in this session' },
];
const silentLine = ({ id, title, reason }) => `- ${title} (${id}): not installed; ${reason}\n`;
const [HAYSTACK_SILENT, SESSIONS_SILENT, CHRONICLE_SILENT, MANURE_SILENT, BLABBER_SILENT] = REMOTE_SILENT;
/** The sources without hits of a call, in the order of the list: the remote ones with the local ones in their places. */
const silentWith = ({ historian = [], archive = [] }) => [HAYSTACK_SILENT, ...historian, SESSIONS_SILENT, CHRONICLE_SILENT, ...archive, MANURE_SILENT, BLABBER_SILENT];
const journalWithAnEpisode = t => (agentDir, cwd) => journalOf(t, agentDir, cwd).begin('an-earlier-session', 'Gateway restart', ['The KESTREL gateway was restarted at noon', 'The restart cleared the queue']);

test('real Pi: one recall reaches the Historian and the context archive, and a tool_call handler sees the nested calls with their parent', { timeout: 60000 }, async t => {
  const f = await realSession(t, { history: archivableHistory, prepare: journalWithAnEpisode(t) });
  await archive(f);
  const [message] = await f.turn([recallCall('one', { query: 'kestrel gateway', limit: 1 })]);
  assert.equal(message.isError, false, message.content[0].text);
  const text = message.content[0].text;
  assert.ok(text.startsWith(`${RECALL_FIRST_LINE}\n\n## Historian (historian): 1 of 1 hits, mode words (its own: none was chosen), searched this project's journal\n`), text);
  assert.ok(text.includes("\n## Context archive (archive): 1 of 12 hits, mode words (its own: none was chosen), searched the archived tool text of this session's branch\n"), text);
  // The sources that this session does not have are named after the hits, each with its status.
  assert.ok(text.endsWith(`\nSources without hits:\n${REMOTE_SILENT.map(silentLine).join('')}`), text);
  assert.deepEqual(message.details.groups.map(group => [group.id, group.hits.length]), [['historian', 1], ['archive', 1]]);
  assert.deepEqual(message.details.silent, REMOTE_SILENT);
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
  assert.ok(declared.description.startsWith('Search the records of earlier work with one query, put at once to those of these sources that this session has: haystack ('));
  assert.deepEqual(Object.keys(declared.parameters.properties), ['query', 'read', 'sources', 'scope', 'after', 'before', 'mode', 'limit']);
  assert.deepEqual(f.errors, []);
});

test('real Pi: a source whose tool is withdrawn is unavailable with the reason, one that is not loaded is not installed, and neither is called', { timeout: 60000 }, async t => {
  // The Historian is off by default and this project's journal has no episode: its tool is registered and hidden.
  const f = await realSession(t, { history: archivableHistory });
  await archive(f);
  const [withdrawn] = await f.turn([recallCall('withdrawn', { query: 'kestrel gateway', limit: 1 })]);
  assert.deepEqual(withdrawn.details.groups.map(group => group.id), ['archive'], 'the archive still answers');
  assert.deepEqual(withdrawn.details.silent, silentWith({ historian: [{ id: 'historian', title: 'Historian', status: 'unavailable',
    reason: "its tool historian_recall is withdrawn: the Historian offers it while it is on for this session or this project's journal has an episode" }] }));
  assert.ok(withdrawn.content[0].text.endsWith(`\nSources without hits:\n${silentLine(HAYSTACK_SILENT)}- Historian (historian): unavailable; its tool historian_recall is withdrawn: the Historian offers it while it is on for this session or this project's journal has an episode\n${silentLine(SESSIONS_SILENT)}${silentLine(CHRONICLE_SILENT)}${silentLine(MANURE_SILENT)}${silentLine(BLABBER_SILENT)}`));
  assert.deepEqual(f.seen.filter(call => call.parent === 'withdrawn').map(call => call.tool), [ARCHIVE_TOOL]);
  assert.deepEqual(f.errors, []);

  // A session without the Historian's extension, with the archive off and nothing archived on the branch.
  const bare = await realSession(t, { extensions: EXTENSION_NAMES.filter(name => name !== 'ponygirls-historian') });
  await bare.session.prompt('/context-archive off');
  const [nothing] = await bare.turn([recallCall('nothing', { query: 'kestrel gateway' })]);
  assert.equal(nothing.isError, false, 'a call that reaches no source is still an answer');
  assert.equal(nothing.content[0].text, `${RECALL_FIRST_LINE}\n\nSources without hits:\n${silentLine(HAYSTACK_SILENT)}` +
    // A tool that is no MCP server's is not registered, and no more is said.
    `- Historian (historian): not installed; its tool historian_recall is not registered in this session\n${silentLine(SESSIONS_SILENT)}${silentLine(CHRONICLE_SILENT)}` +
    `- Context archive (archive): unavailable; its tool context_recall is withdrawn: the context archive offers it while it is on for this session or this branch has archives\n${silentLine(MANURE_SILENT)}${silentLine(BLABBER_SILENT)}`);
  assert.deepEqual(bare.seen.filter(call => call.parent !== undefined), [], 'nothing was called');
  assert.equal(nothing.nestedCalls, undefined);
  assert.deepEqual(bare.errors, []);
});

test('real Pi: a hook that refuses a nested call fails that source alone, and a tool left out of the active tools is not called', { timeout: 60000 }, async t => {
  const f = await realSession(t, { history: archivableHistory, prepare: journalWithAnEpisode(t),
    onToolCall: event => event.toolName === HISTORIAN_TOOL && event.parentToolCallId !== undefined ? { block: true, reason: 'journal reads are not approved here' } : undefined });
  await archive(f);
  const [blocked] = await f.turn([recallCall('blocked', { query: 'kestrel gateway', limit: 1 })]);
  assert.deepEqual(blocked.details.groups.map(group => [group.id, group.hits.length]), [['archive', 1]]);
  assert.deepEqual(blocked.details.silent, silentWith({ historian: [{ id: 'historian', title: 'Historian', status: 'failed', reason: 'journal reads are not approved here' }] }));
  // Pi lets a tool call a direct tool only while it is active.
  f.session.setActiveToolsByName(f.session.getActiveToolNames().filter(name => name !== ARCHIVE_TOOL));
  const [inactive] = await f.turn([recallCall('inactive', { query: 'kestrel gateway', limit: 1 })]);
  assert.deepEqual(inactive.details.silent, silentWith({ historian: [{ id: 'historian', title: 'Historian', status: 'failed', reason: 'journal reads are not approved here' }],
    archive: [{ id: 'archive', title: 'Context archive', status: 'unavailable', reason: 'its tool context_recall is registered but not active in this session, so no tool can call it' }] }));
  assert.deepEqual(f.seen.filter(call => call.parent === 'inactive').map(call => call.tool), [HISTORIAN_TOOL]);
  assert.deepEqual(f.errors, []);
});

test('real Pi: in a session that never calls recall the extension has registered the tool and the command of its pane, and done nothing else', { timeout: 60000 }, async t => {
  const f = await realSession(t, { history: archivableHistory, prepare: journalWithAnEpisode(t) });
  const extension = f.loader.getExtensions().extensions.find(each => each.path.endsWith('ponygirls-recall'));
  assert.deepEqual([...extension.tools.keys()], [RECALL_TOOL]);
  assert.deepEqual([...extension.commands.keys()], ['recall']);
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

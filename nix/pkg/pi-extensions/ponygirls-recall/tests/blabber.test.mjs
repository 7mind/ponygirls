// Blabber as a source under its own guard: how an answer marks the text it forwards, what the adapter makes of a
// query and of the tool's recorded answers, and a session with both extensions, in which Blabber's extension withholds
// through `recall` what it withholds of its own search result.
import assert from 'node:assert/strict';
import test from 'node:test';
import { readFileSync } from 'node:fs';
import { join } from 'node:path';
import { Accept } from '@ponygirls/blabber-api/blabber/api/Accept.js';
import { AgentInfo } from '@ponygirls/blabber-api/blabber/api/AgentInfo.js';
import { AttachRequest } from '@ponygirls/blabber-api/blabber/api/AttachRequest.js';
import { PostRequest } from '@ponygirls/blabber-api/blabber/api/PostRequest.js';
import { SearchMode } from '@ponygirls/blabber-api/blabber/api/SearchMode.js';
import { registerBlabber } from '../../ponygirls-blabber/index.ts';
import { MARKER_ALPHABET } from '../../ponygirls-blabber/src/framing.ts';
import { OWN_USER_MESSAGE_RULES, OWN_USER_MESSAGE_VARIANT } from '../../ponygirls-blabber/src/policy.ts';
import { PRODUCTION_TIMING } from '../../ponygirls-blabber/src/timing.ts';
import { SEARCH_WITHHELD } from '../../ponygirls-blabber/src/tool.ts';
import { ManualScheduler, settle, TEST_EPOCH_MS } from '../../ponygirls-blabber/tests/support/manual-scheduler.ts';
import { ScriptedService } from '../../ponygirls-blabber/tests/support/contract.ts';
import { RECALL_FIRST_LINE, answerContent, answerOf, answerText } from '../src/answer.ts';
import { BLABBER, BLABBER_LONGEST_QUERY, BLABBER_TOOL } from '../src/blabber.ts';
import { DEFAULT_BOUNDS, recall } from '../src/call.ts';
import { SOURCES } from '../src/sources.ts';
import { RecallStatistics } from '../src/statistics.ts';
import { RECALL_TOOL, recallTool } from '../src/tool.ts';
import { NEVER, SESSION_PROJECT, archivableHistory, archive, archivedNote, finished, hitsOf, manualTimers, plainQuery, realSession, scriptedSource } from './fixtures.mjs';
import { BLABBER_CASES, verifyBlabber } from './remote-cases.mjs';

const FIXTURE = JSON.parse(readFileSync(join(import.meta.dirname, 'fixtures', 'blabber.json'), 'utf8'));
/** The recorded outcome of a case: what the real tool answered, with its details. */
const recorded = name => structuredClone(FIXTURE.cases.find(each => each.name === name).outcome);
const SOURCE_QUERY = { query: 'kestrel gateway', mode: 'lexical', scope: 'project', project: SESSION_PROJECT, after: null, before: null, limit: 10 };
/** The tool as its extension registers it when it lists these modes. */
const registeredWith = modes => [{ name: BLABBER_TOOL, parameters: { type: 'object', properties: { action: { type: 'string' }, mode: { type: 'string', enum: modes } } } }];
const COLD = registeredWith(['lexical']), WARM = registeredWith(['lexical', 'semantic', 'hybrid']);

test('blabber: the answers its real tool gave read as the hits they hold, each under the guard of the tool with the result\'s own details', () => {
  assert.equal(FIXTURE.service, 'blabber');
  // Where the answers came from: a server built from a commit of this repository, by the script named.
  assert.match(FIXTURE.recorded.commit, /^[0-9a-f]{40}$/);
  assert.equal(FIXTURE.recorded.dirty, false, 'recorded from a committed tree');
  assert.equal(FIXTURE.recorded.by, 'tests/real/blabber.mjs');
  assert.match(FIXTURE.recorded.server, /\/libexec\/blabber-server$/);
  assert.equal(FIXTURE.cases.length, BLABBER_CASES.length);
  verifyBlabber(FIXTURE.cases, FIXTURE.registered);
  for (const each of FIXTURE.cases) assert.equal(each.outcome.isError, /^a refused /.test(each.name), each.name);
});

/** A scripted host with the tool as registered with `registered`, which answers a search with `answer`. */
function hostOf(registered, answer) {
  const calls = [];
  return { calls,
    registered: () => registered.map(tool => ({ ...tool, exposure: 'direct' })), active: () => registered.map(tool => tool.name),
    async execute(tool, args) { calls.push({ tool, args }); return answer; } };
}
const askedOf = async (host, overrides) => (await finished(recall([BLABBER], plainQuery({ query: 'kestrel gateway', sources: ['blabber'], limit: 10, ...overrides }), host, manualTimers(), DEFAULT_BOUNDS, NEVER)))[0];

test('modes: the adapter asks for a mode only where the registered tool lists it now; any other mode is not applicable, without a call and without another mode in its place', async () => {
  const lexical = recorded('lexical'), hybrid = recorded('hybrid');
  // Cold: the tool lists lexical until a search of the membership has read what its server serves.
  for (const [label, registered] of [['cold, or warm on a server with lexical only', COLD], ['a tool that lists lexical and semantic', registeredWith(['lexical', 'semantic'])]]) {
    const host = hostOf(registered, lexical);
    const refused = await askedOf(host, { mode: 'hybrid' });
    assert.deepEqual([refused.status, host.calls], ['not-applicable', []], label);
    assert.equal(refused.reason, `its tool takes mode ${registered[0].parameters.properties.mode.enum.join(', ')} now, not hybrid; it lists the modes its server serves once a search has read them, which a call without a mode does`);
    const taken = await askedOf(host, { mode: 'lexical' });
    assert.deepEqual([taken.status, taken.mode, host.calls], ['answered', 'lexical', [{ tool: BLABBER_TOOL, args: { action: 'search', query: 'kestrel gateway', mode: 'lexical', limit: 10 } }]], label);
  }
  // Without a mode the call names none, whatever the tool lists: the tool takes its own default, and the heading names the mode it answered in.
  for (const registered of [COLD, WARM]) {
    const host = hostOf(registered, recorded('its own default'));
    const own = await askedOf(host, {});
    assert.deepEqual([own.status, own.mode, own.modeChosen, host.calls], ['answered', 'hybrid', false, [{ tool: BLABBER_TOOL, args: { action: 'search', query: 'kestrel gateway', limit: 10 } }]]);
  }
  // Warm on a server with the mode asked for: asked in that mode.
  const warm = hostOf(WARM, hybrid);
  const ranked = await askedOf(warm, { mode: 'hybrid' });
  assert.deepEqual([ranked.status, ranked.mode, ranked.modeChosen, warm.calls], ['answered', 'hybrid', true, [{ tool: BLABBER_TOOL, args: { action: 'search', query: 'kestrel gateway', mode: 'hybrid', limit: 10 } }]]);
  // The tool has no literal mode, and no dates; a query longer than it takes is not put to it.
  for (const [overrides, reason] of [[{ mode: 'literal' }, 'it cannot search in mode literal; it has lexical, semantic, hybrid'], [{ after: '2026-12-01' }, 'it cannot narrow a search by date (after, before)'],
    [{ query: 'k'.repeat(BLABBER_LONGEST_QUERY + 1) }, `its tool takes a query of at most ${BLABBER_LONGEST_QUERY} UTF-16 units; this one has ${BLABBER_LONGEST_QUERY + 1}`]]) {
    const host = hostOf(WARM, lexical);
    assert.deepEqual([await askedOf(host, overrides), host.calls], [{ id: 'blabber', title: 'Blabber', status: 'not-applicable', reason }, []]);
  }
  // A tool whose parameters do not list its modes: a chosen mode is not asked of it, and a call without one is made.
  for (const parameters of [undefined, null, {}, { properties: {} }, { properties: { mode: { type: 'string' } } }, { properties: { mode: { enum: 'lexical' } } }]) {
    const host = hostOf([{ name: BLABBER_TOOL, parameters }], lexical);
    const unlisted = await askedOf(host, { mode: 'lexical' });
    assert.deepEqual([unlisted.status, unlisted.reason, host.calls], ['not-applicable', 'its tool does not say which modes it takes now, so mode lexical was not asked of it', []], JSON.stringify(parameters));
    assert.equal(BLABBER.plan({ ...SOURCE_QUERY, mode: 'default' }, [{ name: BLABBER_TOOL, parameters }]).kind, 'call');
  }
});

test('no hit has a read line: the tool\'s read takes no room, so a call of it could show another room than the hit\'s; the hit names its room and says so', () => {
  const reading = BLABBER.read(recorded('lexical'), SOURCE_QUERY);
  assert.equal(reading.kind, 'hits');
  assert.equal(reading.hits.length, 3);
  for (const hit of reading.hits) {
    assert.equal(hit.read, null);
    assert.match(hit.what, /^message #\d+ of room recall-(fixture|elsewhere) \(no read line: blabber's read takes no room\): [a-z]+\/[a-z]+ → room, \d{4}-\d\d-\d\dT\d\d:\d\dZ$/);
  }
  // In the answer: the line of the hit and its excerpt, and no line that begins a read.
  const [result] = [{ id: 'blabber', title: 'Blabber', status: 'answered', mode: 'lexical', modeChosen: true, searched: 'the rooms', durationMs: 1, hits: reading.hits, total: reading.total, partial: null, forwarded: reading.forwarded }];
  const text = answerText(answerOf([result], 12000));
  assert.equal(text.includes('read:'), false, text);
  assert.ok(text.includes('1. message #1 of room recall-elsewhere (no read line: blabber\'s read takes no room): alice/palette → room, '), text);
  assert.ok(text.includes('\n   The dashboards take the palette of the kestrel gateway.\n'), text);
  // The tool's own read has no parameter that names a room: were there one, a hit could name its room in a read call.
  assert.deepEqual(Object.keys(FIXTURE.registered[0].parameters.properties).filter(name => /room/i.test(name)), ['room']);
  assert.match(FIXTURE.registered[0].parameters.properties.room.description, /^search: /, 'the one parameter that names a room is of the search');
});

test('an answer in another form than the adapter reads fails the source and shows nothing of the text, which is under the tool\'s guard', async () => {
  const good = recorded('lexical');
  const text = change => { const outcome = structuredClone(good); outcome.text = change(outcome.text.split('\n')).join('\n'); return outcome; };
  const marker = /^\[blabber ([a-z2-7]{6})\]/.exec(good.text)[1];
  const variants = [
    ['another first line', text(all => [all[0].replace('search results you asked for with the blabber tool', 'results'), ...all.slice(1)])],
    ['a hit without its header', text(all => all.filter(line => !line.includes('] rank 1 ·')))],
    ['a header in another form', text(all => all.map(line => line.replace('] rank 1 · room ', '] rank 1 in room ')))],
    ['a line that is neither the tool\'s nor a message\'s', text(all => [...all.slice(0, 3), 'The kestrel gateway restart is done node by node.', ...all.slice(3)])],
    ['fewer hits than the first line counts', text(all => all.filter(line => !line.includes('] rank 3 ·') && !line.startsWith(`${marker}| Remember`)))],
    ['another mode than was asked for', text(all => [all[0].replace(', lexical search in ', ', hybrid search in '), ...all.slice(1)])],
    ['the text that withholds a search', { ...good, text: SEARCH_WITHHELD }],
    ['no text', { ...good, text: '' }],
  ];
  for (const [label, outcome] of variants) {
    assert.deepEqual(BLABBER.read(outcome, SOURCE_QUERY), { kind: 'failed', reason: 'its answer is not in the form that this adapter reads' }, label);
    const result = await askedOf(hostOf(WARM, outcome), { mode: 'lexical' });
    assert.deepEqual([result.status, result.reason, 'forwarded' in result], ['failed', 'its answer is not in the form that this adapter reads', false], label);
  }
  // An error of the tool is its reason in one line: the tool's extension does not guard an error, which holds nothing of a room.
  assert.deepEqual(BLABBER.read({ text: 'unavailable: this session is not attached to room deploy-sync yet,\nso nothing was sent', isError: true, structured: null, details: undefined }, SOURCE_QUERY),
    { kind: 'failed', reason: 'unavailable: this session is not attached to room deploy-sync yet, so nothing was sent' });
});

/** The tool `recall` over these sources on a scripted pi, whose tools answer as `answers` says by name. */
function toolWith(sources, registered, answers) {
  const pi = { getAllTools: () => registered.map(tool => ({ ...tool, exposure: 'direct' })), getActiveTools: () => registered.map(tool => tool.name) };
  const tool = recallTool(pi, { sources, timers: manualTimers(), bounds: DEFAULT_BOUNDS, statistics: new RecallStatistics(sources.map(source => source.id)), project: () => SESSION_PROJECT });
  return params => tool.execute('call', params, undefined, undefined, { cwd: '/work', executeTool: async name => {
    const answer = answers[name];
    if (answer instanceof Error) return { isError: true, result: { content: [{ type: 'text', text: answer.message }] } };
    return { isError: false, result: typeof answer === 'string' ? { content: [{ type: 'text', text: answer }] } : { content: [{ type: 'text', text: answer.text }], details: answer.details } };
  } });
}
const BEFORE = scriptedSource('before'), AFTER = scriptedSource('after');
const plain = name => ({ name, parameters: {} });
const texts = result => result.content.map(part => { assert.equal(part.type, 'text'); return part.text; });

test('the marking: the text of a guarded source is a content block of its own, named in details.forwarded with its tool, the result\'s own details and the block; the blocks joined are the answer', async () => {
  const lexical = recorded('lexical'), none = recorded('lexical, no hit');
  const registered = [plain('before_tool'), ...WARM, plain('after_tool')];
  const answers = { before_tool: hitsOf('before', 1), blabber: lexical, after_tool: hitsOf('after', 1) };
  // Between two groups: three blocks, the second the group of Blabber and nothing else.
  const between = await toolWith([BEFORE, BLABBER, AFTER], registered, answers)({ query: 'kestrel gateway', mode: 'lexical' });
  const [head, group, tail] = texts(between);
  assert.equal(between.content.length, 3);
  assert.ok(head.startsWith(`${RECALL_FIRST_LINE}\n\n## Title of before (before): `) && head.endsWith('\n'), head);
  assert.ok(group.startsWith('\n## Blabber (blabber): 3 of 3 hits, mode lexical, searched the messages of every room of which the account of this session is a member, archived rooms left out\n1. message #'), group);
  assert.ok(group.endsWith('kestrel gateway restart.\n') || group.endsWith('.\n'), group);
  assert.ok(tail.startsWith('\n## Title of after (after): '), tail);
  for (const excerpt of ['The dashboards take the palette of the kestrel gateway.', 'The kestrel gateway restart is done node by node, never the whole pool.', 'Remember: the queue is not drained by a kestrel gateway restart.']) {
    assert.ok(group.includes(excerpt), excerpt);
    assert.equal(head.includes(excerpt) || tail.includes(excerpt), false, 'the text of a room is in its block alone');
  }
  assert.equal(`${head}${tail}`.includes('recall-fixture'), false, 'nothing of the rooms outside the block');
  // The shape that Blabber's extension reads: {tool, details, block}, the details the search's own, unchanged.
  assert.deepEqual(between.details.forwarded, [{ tool: 'blabber', details: lexical.details, block: 1 }]);
  assert.deepEqual(Object.keys(between.details), ['notice', 'groups', 'silent', 'forwarded']);
  // The values of the answer are what they are without a guard, and the blocks joined are their text.
  const { forwarded: _forwarded, ...values } = between.details;
  assert.equal(texts(between).join(''), answerText(values));

  // Last of the groups, before the list of the sources without hits, and with a source that could not be searched named first.
  const failing = { ...answers, before_tool: new Error('the first source is down'), after_tool: '{"total":0,"hits":[]}' };
  const listed = await toolWith([BEFORE, BLABBER, AFTER], registered, failing)({ query: 'kestrel gateway' });
  assert.equal(listed.content.length, 3);
  assert.ok(texts(listed)[0].startsWith(`${RECALL_FIRST_LINE}\n\nCould not be searched, so nothing is known of what they hold:\n- Title of before (before): failed; the first source is down\n`), texts(listed)[0]);
  assert.ok(texts(listed)[1].startsWith('\n## Blabber (blabber): 3 of 3 hits, mode lexical (its own: none was chosen), '));
  assert.ok(texts(listed)[2].startsWith('\nSources without hits:\n- Title of after (after): empty; '), texts(listed)[2]);
  assert.deepEqual(listed.details.forwarded, [{ tool: 'blabber', details: lexical.details, block: 1 }]);
  // Alone: the first line is a block, the group the other.
  const alone = await toolWith([BLABBER], WARM, answers)({ query: 'kestrel gateway' });
  assert.deepEqual([texts(alone)[0], alone.content.length, alone.details.forwarded], [`${RECALL_FIRST_LINE}\n`, 2, [{ tool: 'blabber', details: lexical.details, block: 1 }]]);

  // A search that found nothing is a search's result too: its line of the list is a block of its own, wherever it stands in the list.
  for (const [sources, order, at] of [[[BEFORE, BLABBER, AFTER], ['before_tool', 'blabber', 'after_tool'], 1], [[BLABBER, BEFORE], ['blabber', 'before_tool'], 1], [[BEFORE, BLABBER], ['before_tool', 'blabber'], 1]]) {
    const empty = await toolWith(sources, order.map(name => name === 'blabber' ? WARM[0] : plain(name)), { before_tool: '{"total":0,"hits":[]}', after_tool: '{"total":0,"hits":[]}', blabber: none })({ query: 'zeppelin', mode: 'lexical' });
    assert.equal(texts(empty)[at], '- Blabber (blabber): empty; mode lexical, searched the messages of every room of which the account of this session is a member, archived rooms left out\n');
    assert.deepEqual(empty.details.forwarded, [{ tool: 'blabber', details: none.details, block: at }], sources.map(source => source.id).join());
    assert.equal(empty.content.length, sources.at(-1) === BLABBER ? 2 : 3);
    const { forwarded: _marks, ...rest } = empty.details;
    assert.equal(texts(empty).join(''), answerText(rest));
  }
  // An excerpt of another source that quotes a line or a heading of Blabber's does not move the block: a source's text stands at the beginning of a line.
  const quoting = scriptedSource('quoting', { read: () => ({ kind: 'hits', total: 1, partial: null, hits: [{ what: '## Blabber (blabber): 3 of 3 hits', excerpt: '- Blabber (blabber): empty; mode lexical, searched the messages of every room of which the account of this session is a member, archived rooms left out', read: { tool: 'quoting_tool', args: {} } }] }) });
  for (const answer of [none, lexical]) {
    const quoted = await toolWith([quoting, BLABBER], [plain('quoting_tool'), ...WARM], { quoting_tool: 'anything', blabber: answer })({ query: 'kestrel gateway', mode: 'lexical' });
    assert.deepEqual(quoted.details.forwarded, [{ tool: 'blabber', details: answer.details, block: 1 }]);
    assert.ok(texts(quoted)[0].includes('   - Blabber (blabber): empty; mode lexical'), 'the quotation stays in the block of the source that quoted');
    assert.match(texts(quoted)[1], /^(\n## |- )Blabber \(blabber\): /);
  }
});

test('an answer without a guarded source is one block and its details have no mark: a failed, an unavailable and an unasked Blabber forward nothing', async () => {
  const registered = [plain('before_tool'), ...WARM];
  const cases = [
    ['no Blabber among the sources', [BEFORE], registered, { before_tool: hitsOf('before', 2) }, {}],
    ['the tool answers with an error', [BEFORE, BLABBER], registered, { before_tool: hitsOf('before', 2), blabber: new Error('unavailable: the Blabber server cannot be reached (connection refused)') }, {}],
    ['a mode the tool does not list', [BEFORE, BLABBER], [plain('before_tool'), ...COLD], { before_tool: hitsOf('before', 2), blabber: recorded('hybrid') }, { mode: 'hybrid' }],
    ['the tool is not registered', [BEFORE, BLABBER], [plain('before_tool')], { before_tool: hitsOf('before', 2) }, {}],
    ['an answer the adapter cannot read', [BEFORE, BLABBER], registered, { before_tool: hitsOf('before', 2), blabber: { text: 'another form', details: recorded('lexical').details } }, {}],
  ];
  for (const [label, sources, tools, answers, params] of cases) {
    const result = await toolWith(sources, tools, answers)({ query: 'kestrel gateway', ...params });
    assert.equal(result.content.length, 1, label);
    assert.deepEqual(Object.keys(result.details), ['notice', 'groups', 'silent'], label);
    assert.equal(result.content[0].text, answerText(result.details), label);
  }
  // The function itself: no guard, one block of the whole text; a guard of a source that the answer does not hold is a broken invariant.
  const answer = answerOf([{ id: 'before', title: 'Title of before', status: 'empty', mode: 'words', modeChosen: false, searched: 'everything', durationMs: 1, partial: null }], 12000);
  assert.deepEqual(answerContent(answer, new Map()), { blocks: [answerText(answer)], forwarded: [] });
  assert.throws(() => answerContent(answer, new Map([['blabber', { tool: 'blabber', details: {} }]])), /Recall invariant violated: the text of the source blabber is not in the answer exactly once/);
});

test('the texts a model reads name Blabber where the other sources are, and say what is true of it', () => {
  const tool = recallTool({ getAllTools: () => [], getActiveTools: () => [] }, { sources: SOURCES, timers: manualTimers(), bounds: DEFAULT_BOUNDS, statistics: new RecallStatistics([]), project: () => SESSION_PROJECT });
  assert.ok(tool.description.includes("blabber (the messages of the chat rooms of this session's account, in the modes its server serves)"), tool.description);
  assert.ok(tool.description.includes('and, where a call can be named that reads that record, a line "read:" with a tool and its arguments'), tool.description);
  assert.equal(tool.parameters.properties.sources.description, 'Ask only these sources, of: haystack, historian, chronicle, archive, manure, blabber (default: every one)');
  assert.equal(BLABBER.offered, 'the Blabber extension offers it while this session is attached to a room (/blabber enable <room>)');
  assert.deepEqual([BLABBER.abilities.project, BLABBER.abilities.dates, BLABBER.place, BLABBER.tools], [false, false, 'remote', ['blabber']]);
  assert.deepEqual(tool.reachesTools({ query: 'q', sources: ['blabber'] }), ['blabber']);
});

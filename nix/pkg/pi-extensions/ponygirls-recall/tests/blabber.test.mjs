// Blabber as a source under its own guard: how an answer says that it holds a search's text, what the adapter makes
// of a query and of the tool's recorded answers, and a session with both extensions, in which Blabber's extension
// withholds an answer of `recall` that holds a search's text when it withholds that search's own result.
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
import { RECALL_FIRST_LINE, answerOf, answerText } from '../src/answer.ts';
import { BLABBER, BLABBER_LONGEST_QUERY, BLABBER_TOOL } from '../src/blabber.ts';
import { DEFAULT_BOUNDS, recall } from '../src/call.ts';
import { SOURCES } from '../src/sources.ts';
import { RecallStatistics } from '../src/statistics.ts';
import { RECALL_TOOL, recallTool } from '../src/tool.ts';
import { ARCHIVE_TOOL } from '../src/archive.ts';
import { assistant } from '../../ponygirls-context-archive/tests/fixtures.mjs';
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
/** The same adapter without its mark: what the answer is without a guard. */
const UNGUARDED = { ...BLABBER, read: (outcome, query) => { const { forwarded: _forwarded, ...reading } = BLABBER.read(outcome, query); return reading; } };
const ROOM_TEXTS = ['The dashboards take the palette of the kestrel gateway.', 'The kestrel gateway restart is done node by node, never the whole pool.', 'Remember: the queue is not drained by a kestrel gateway restart.'];

test('the marking: an answer with a guarded source is one block of the same text as without the guard; its details name the tool with the result\'s own details and hold nothing of what that source found', async () => {
  const lexical = recorded('lexical'), none = recorded('lexical, no hit');
  const registered = [plain('before_tool'), ...WARM, plain('after_tool')];
  const answers = { before_tool: hitsOf('before', 1), blabber: lexical, after_tool: hitsOf('after', 1) };
  /** One call with the adapter, and the same call with the adapter that does not mark its reading. */
  const both = async (sources, tools, scripted, params) => [await toolWith(sources, tools, scripted)(params), await toolWith(sources.map(source => source === BLABBER ? UNGUARDED : source), tools, scripted)(params)];
  const [between, whole] = await both([BEFORE, BLABBER, AFTER], registered, answers, { query: 'kestrel gateway', mode: 'lexical' });
  // The content is what it is without a guard: one block, the same bytes.
  assert.deepEqual(between.content, whole.content);
  assert.equal(between.content.length, 1);
  for (const excerpt of ROOM_TEXTS) assert.ok(texts(between)[0].includes(excerpt), excerpt);
  // The shape that Blabber's extension reads: {tool, details}, the details the search's own, unchanged, and nothing else.
  assert.deepEqual(between.details.forwarded, [{ tool: 'blabber', details: lexical.details }]);
  assert.deepEqual(Object.keys(between.details), ['notice', 'groups', 'silent', 'forwarded']);
  // The values of the answer hold nothing of what the guarded source found: its hits are counted and have no text.
  // The other sources' values are what they are without a guard.
  assert.deepEqual(between.details.groups.map(each => each.id), ['before', 'blabber', 'after']);
  assert.deepEqual(between.details.groups[1], { ...whole.details.groups[1], hits: [1, 2, 3].map(() => ({ what: 'in the content of this result, under the guard of its tool', excerpt: null, read: null })) });
  assert.deepEqual([between.details.groups[0], between.details.groups[2], between.details.silent, between.details.notice], [whole.details.groups[0], whole.details.groups[2], whole.details.silent, whole.details.notice]);
  const { forwarded: marks, ...kept } = between.details;
  for (const text of [...ROOM_TEXTS, 'recall-fixture', 'recall-elsewhere', 'alice/']) assert.equal(JSON.stringify(kept).includes(text), false, `the values do not hold "${text}"`);
  // The mark is the search's own details, which name its rooms and hold no text of a message.
  for (const text of [...ROOM_TEXTS, 'alice/']) assert.equal(JSON.stringify(marks).includes(text), false, `the mark does not hold "${text}"`);
  assert.ok(ROOM_TEXTS.every(text => JSON.stringify(whole.details).includes(text)), 'without the guard the values hold the hits');

  // A search that found nothing is a search's result too, which Blabber withholds as any: the answer is marked.
  const scripted = { before_tool: hitsOf('before', 1), after_tool: '{"total":0,"hits":[]}', blabber: none };
  const [empty, emptyWhole] = await both([BEFORE, BLABBER, AFTER], registered, scripted, { query: 'zeppelin', mode: 'lexical' });
  assert.deepEqual(empty.content, emptyWhole.content);
  assert.ok(texts(empty)[0].includes('\n- Blabber (blabber): empty; mode lexical, searched the messages of every room of which the account of this session is a member, archived rooms left out\n'));
  const { forwarded, ...values } = empty.details;
  assert.deepEqual([forwarded, values], [[{ tool: 'blabber', details: none.details }], emptyWhole.details], 'a source without hits has no hit to leave out of the values');
  // Alone, and with a source that could not be searched named first: one block each.
  const failing = { ...answers, before_tool: new Error('the first source is down') };
  for (const [sources, tools] of [[[BLABBER], WARM], [[BEFORE, BLABBER, AFTER], registered]]) {
    const [marked, unmarked] = await both(sources, tools, failing, { query: 'kestrel gateway' });
    assert.deepEqual([marked.content, marked.details.forwarded], [unmarked.content, [{ tool: 'blabber', details: lexical.details }]]);
  }
});

test('an answer without a guarded source has no mark in its details: a failed, an unavailable and an unasked Blabber forward nothing', async () => {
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
});

test('the texts a model reads name Blabber where the other sources are, and say what is true of it', () => {
  const tool = recallTool({ getAllTools: () => [], getActiveTools: () => [] }, { sources: SOURCES, timers: manualTimers(), bounds: DEFAULT_BOUNDS, statistics: new RecallStatistics([]), project: () => SESSION_PROJECT });
  assert.ok(tool.description.includes("blabber (the messages of the chat rooms of this session's account, in the modes its server serves)"), tool.description);
  assert.ok(tool.description.includes('and, where a call can be named that reads that record, a line "read:" with a tool and its arguments'), tool.description);
  assert.equal(tool.parameters.properties.sources.description, 'Ask only these sources, of: haystack, historian, sessions, chronicle, archive, manure, blabber (default: every one)');
  assert.equal(BLABBER.offered, 'the Blabber extension offers it while Blabber is enabled for this session (/blabber enable <room>)');
  assert.deepEqual([BLABBER.abilities.project, BLABBER.abilities.dates, BLABBER.place, BLABBER.tools], [false, false, 'remote', ['blabber']]);
  assert.deepEqual(tool.reachesTools({ query: 'q', sources: ['blabber'] }), ['blabber']);
});

const ROOM = 'deploy-sync', OTHER_ROOM = 'perf-hunt';
const TOKEN = 'AbCdEfGhIjKlMnOpQrStUvWxYz0123456789-_AbCdE';
const DISTINCTIVE = 'The kestrel gateway keeps the harbour quorum at three nodes.';
const WITHHELD = [{ type: 'text', text: SEARCH_WITHHELD }];
const NOT_ATTACHED = `unavailable: this session is not attached to room ${ROOM} yet, so nothing was sent; it attaches on its own when the room can be reached, and /blabber shows why it has not`;

/**
 * A real Pi session with the context archive, recall and the Blabber extension, whose server is the in-memory service
 * of the shared client contract on a manual clock, as Blabber's own tests run it. The session's account is pavel's;
 * `post(room, text)` is a message of another account's session in that room. `gate.attach`, where a test sets it to
 * a promise, holds the session's next attach until it resolves.
 */
async function sessionWithBlabber(t, modes) {
  const scheduler = new ManualScheduler(TEST_EPOCH_MS);
  const service = new ScriptedService(scheduler, ['pavel', 'alice'], modes);
  const gate = { attach: null };
  let markers = 0;
  const blabber = pi => registerBlabber(pi, {
    ownUserMessage: OWN_USER_MESSAGE_RULES[OWN_USER_MESSAGE_VARIANT], defaultsPath: '/agent/blabber.json', home: '/home/fixture',
    readDefaults: () => JSON.stringify({ version: 1, endpoint: 'https://blabber.example', tokenFile: '/run/secrets/blabber-token', allowInsecureHttp: false }),
    env: {}, readToken: () => TOKEN,
    connect: () => {
      const client = service.client('pavel');
      return { ...client, attach: async (request, signal) => { const held = gate.attach; gate.attach = null; if (held !== null) await held; return client.attach(request, signal); } };
    },
    timing: PRODUCTION_TIMING, scheduler, host: { username: () => 'pavel', hostname: () => 'devbox' },
    nextMarker: () => { let value = markers++, marker = ''; for (let index = 0; index < 6; index++) { marker = MARKER_ALPHABET[value % 32] + marker; value = Math.floor(value / 32); } return marker; },
  });
  const f = await realSession(t, { extensions: ['ponygirls-context-archive', 'ponygirls-recall'], history: archivableHistory, beside: [blabber] });
  await archive(f);
  const alice = service.client('alice');
  const attached = new Set();
  let posts = 0;
  return { ...f, gate,
    command: async text => { await f.session.prompt(`/blabber ${text}`); await settle(); },
    post: async (room, text) => {
      const key = `pi:alice-${room}`;
      if (!attached.has(room)) { await alice.attach(new AttachRequest(room, key, new AgentInfo('alice', 'peer-host', 'pi', `alice-${room}`, 'peer/model', 'low'), 'worker', '', Accept.Room, undefined), NEVER); attached.add(room); }
      await alice.post(new PostRequest(room, key, [], text, undefined, `${key}-${++posts}`), NEVER);
    },
    /** One turn without a tool call; returns the messages of its request to the provider. */
    request: async () => { f.replies.push('Noted.'); await f.session.prompt('Continue.'); return f.requests.at(-1); },
    /** The calls of Blabber's tool that recall made. */
    nested: () => f.seen.filter(call => call.parent !== undefined && call.tool === BLABBER_TOOL).map(call => call.input),
  };
}
/** The result of the model's call `id` as a request to the provider holds it: the whole message. */
const resultIn = (request, id) => { const found = request.filter(message => message.role === 'toolResult' && message.toolCallId === id); assert.equal(found.length, 1, id); return found[0]; };
/** What a provider gets of a result of `recall` that is withheld: the one line as its whole content, and no details. */
const assertWithheld = (message, label) => {
  assert.deepEqual(message.content, WITHHELD, label);
  assert.equal('details' in message, false, `${label}: no details`);
};

test('real Pi with both extensions: of a room\'s text a provider gets through recall what it gets of Blabber\'s own search result, in every state of the membership; a withheld answer goes whole, with its details', { timeout: 60000 }, async t => {
  const f = await sessionWithBlabber(t, [SearchMode.Lexical]);
  await f.command(`enable ${ROOM}`);
  await f.post(ROOM, DISTINCTIVE);
  const [direct] = await f.turn([{ id: 'direct', name: BLABBER_TOOL, arguments: { action: 'search', query: 'kestrel harbour' } }]);
  assert.equal(direct.isError, false, direct.content[0].text);
  assert.ok(direct.content[0].text.includes(DISTINCTIVE));
  // One call of recall that the context archive and Blabber both answer.
  const [answer] = await f.turn([{ id: 'through', name: RECALL_TOOL, arguments: { query: 'kestrel gateway', sources: ['archive', 'blabber'] } }]);
  assert.equal(answer.isError, false, answer.content[0].text);
  assert.deepEqual(answer.details.groups.map(group => [group.id, group.hits.length > 0]), [['archive', true], ['blabber', true]]);
  assert.deepEqual(f.nested(), [{ action: 'search', query: 'kestrel gateway', limit: 3 }]);
  // One block, with both groups.
  assert.equal(answer.content.length, 1);
  const text = answer.content[0].text;
  assert.ok(text.startsWith(`${RECALL_FIRST_LINE}\n\n## Context archive (archive): `) && text.includes(archivedNote(0)), text);
  assert.ok(text.includes('\n## Blabber (blabber): 1 of 1 hits, mode lexical (its own: none was chosen), ') && text.includes(`\n   ${DISTINCTIVE}\n`), text);
  // The mark is the one of the search's own result: the same membership, read by the same parser.
  assert.deepEqual(answer.details.forwarded.map(part => [Object.keys(part), part.tool]), [[['tool', 'details'], 'blabber']]);
  const membershipOf = details => [details.action, details.v, details.endpoint, details.owner, details.room];
  assert.deepEqual(membershipOf(answer.details.forwarded[0].details), membershipOf(direct.details));
  assert.deepEqual(membershipOf(direct.details), ['search', 1, 'https://blabber.example', 'pavel', ROOM]);
  // The details of the answer hold the hit, and nothing of its text.
  assert.deepEqual(answer.details.groups[1].hits, [{ what: 'in the content of this result, under the guard of its tool', excerpt: null, read: null }]);
  assert.equal(JSON.stringify(answer.details).includes('quorum'), false);

  /**
   * What the next request to the provider holds of the two results, and everything it holds of every tool result,
   * the `details` included: pi hands them to a provider's adapter with the message. The message itself, which
   * Blabber delivered to this session when it was posted, is no search result and follows Blabber's rule for
   * deliveries.
   */
  const next = async () => {
    const request = await f.request();
    return { own: resultIn(request, 'direct'), through: resultIn(request, 'through'), all: JSON.stringify(request.filter(message => message.role === 'toolResult')) };
  };
  const shown = async label => {
    const { own, through, all } = await next();
    assert.ok(all.includes('quorum'), label);
    assert.deepEqual(own.content, direct.content, `${label}: the search's own result as it was`);
    assert.deepEqual([through.content, through.details], [answer.content, answer.details], `${label}: the answer of recall as it was, with its details`);
  };
  const withheld = async label => {
    const { own, through, all } = await next();
    assert.deepEqual(own.content, WITHHELD, `${label}: the search's own result`);
    // The whole answer is the same line: the group of the other source goes with it, and its details.
    assertWithheld(through, `${label}: the answer of recall`);
    assert.equal(all.includes('quorum'), false, `${label}: nothing of the room's text is in a tool result of the request`);
    assert.equal(all.includes(archivedNote(0)), false, `${label}: the other source's hits went with the answer`);
  };
  await shown('under the membership of the searches');
  await f.command('disable');
  await withheld('Blabber disabled');
  await f.command(`enable ${OTHER_ROOM}`);
  await withheld('another room');
  await f.command(`enable ${ROOM}`);
  await shown('the first membership again');
  // An edit of the context that rewrites the answer's content changes nothing of this: its details still name the search.
  const entry = f.manager.getBranch().find(each => each.type === 'message' && each.message.role === 'toolResult' && each.message.toolCallId === 'through');
  f.manager.appendContextEdit(entry.id, { content: [{ type: 'text', text: 'an edit kept only this:' }, { type: 'text', text: DISTINCTIVE }] });
  assert.ok((await next()).all.includes('quorum'), 'under the search\'s membership the edited content is sent');
  await f.command('disable');
  await withheld('disabled, after an edit of the context');
  assert.deepEqual(f.errors, []);
});

test('real Pi with both extensions, modes: a tool that has not read its server\'s modes, a server with lexical only, and a server with the mode asked for', { timeout: 60000 }, async t => {
  const NOT_NOW = 'its tool takes mode lexical now, not hybrid; it lists the modes its server serves once a search has read them, which a call without a mode does';
  const ask = async (f, id, mode) => (await f.turn([{ id, name: RECALL_TOOL, arguments: { query: 'kestrel gateway', sources: ['blabber'], ...(mode === null ? {} : { mode }) } }]))[0];
  for (const [label, modes, warmHybrid] of [['a server with lexical only', [SearchMode.Lexical], false], ['a server with every mode', [SearchMode.Lexical, SearchMode.Semantic, SearchMode.Hybrid], true]]) {
    const f = await sessionWithBlabber(t, modes);
    await f.command(`enable ${ROOM}`);
    await f.post(ROOM, DISTINCTIVE);
    // Cold: the tool lists lexical; hybrid is not applicable, and no call is made.
    const cold = await ask(f, 'cold', 'hybrid');
    assert.deepEqual([cold.details.silent, f.nested(), 'forwarded' in cold.details], [[{ id: 'blabber', title: 'Blabber', status: 'not-applicable', reason: NOT_NOW }], [], false], label);
    // A call without a mode: the tool's own default, which is the first search of the membership.
    const own = await ask(f, 'own', null);
    assert.deepEqual(own.details.groups.map(group => [group.id, group.mode, group.modeChosen]), [['blabber', warmHybrid ? 'hybrid' : 'lexical', false]], label);
    assert.deepEqual(f.nested(), [{ action: 'search', query: 'kestrel gateway', limit: 3 }], label);
    // Warm: hybrid is asked for where the server serves it, and still not applicable where it does not.
    const warm = await ask(f, 'warm', 'hybrid');
    if (warmHybrid) {
      assert.deepEqual(warm.details.groups.map(group => [group.id, group.mode, group.modeChosen]), [['blabber', 'hybrid', true]], label);
      assert.deepEqual(f.nested().at(-1), { action: 'search', query: 'kestrel gateway', mode: 'hybrid', limit: 3 }, label);
    } else {
      assert.deepEqual([warm.details.silent, f.nested().length], [[{ id: 'blabber', title: 'Blabber', status: 'not-applicable', reason: NOT_NOW }], 1], label);
    }
    const lexical = await ask(f, 'lexical', 'lexical');
    assert.deepEqual([lexical.details.groups.map(group => [group.id, group.mode, group.modeChosen]), f.nested().at(-1)], [[['blabber', 'lexical', true]], { action: 'search', query: 'kestrel gateway', mode: 'lexical', limit: 3 }], label);
    assert.deepEqual(f.errors, [], label);
  }
});

test('real Pi with both extensions, availability: disabled, the tool is hidden and the source unavailable without a call; enabled and not yet attached, the tool is called and its own answer fails the source; attached, it answers', { timeout: 60000 }, async t => {
  const f = await sessionWithBlabber(t, [SearchMode.Lexical]);
  const ask = async id => (await f.turn([{ id, name: RECALL_TOOL, arguments: { query: 'kestrel gateway', sources: ['blabber'] } }]))[0];
  const toolNow = () => f.session.getActiveToolNames().includes(BLABBER_TOOL);
  // Blabber disabled: its extension has withdrawn the tool, and the source says so in the extension's words. Nothing is called.
  const hidden = await ask('hidden');
  assert.deepEqual([hidden.details.silent, f.nested(), toolNow()], [[{ id: 'blabber', title: 'Blabber', status: 'unavailable',
    reason: 'its tool blabber is withdrawn: the Blabber extension offers it while Blabber is enabled for this session (/blabber enable <room>)' }], [], false]);
  assert.ok(hidden.content[0].text.endsWith('\nSources without hits:\n- Blabber (blabber): unavailable; its tool blabber is withdrawn: the Blabber extension offers it while Blabber is enabled for this session (/blabber enable <room>)\n'));
  await f.command(`enable ${ROOM}`);
  await f.post(ROOM, DISTINCTIVE);
  // The session is started again with its saved state, as a reload starts it, and the attach of that start is held:
  // Blabber is enabled, the tool is there, and the room has not confirmed the session yet.
  let release;
  await f.session.extensionRunner.emit({ type: 'session_shutdown', reason: 'reload' });
  f.gate.attach = new Promise(resolve => { release = resolve; });
  await f.session.extensionRunner.emit({ type: 'session_start', reason: 'reload' });
  await settle();
  assert.equal(toolNow(), true, 'enabled and not yet attached: the tool is offered');
  const pending = await ask('pending');
  // The nested call is made, and the tool's own answer is the source's failure, named before any group.
  assert.deepEqual(f.nested(), [{ action: 'search', query: 'kestrel gateway', limit: 3 }]);
  assert.deepEqual([pending.details.groups, pending.details.silent, 'forwarded' in pending.details], [[], [{ id: 'blabber', title: 'Blabber', status: 'failed', reason: NOT_ATTACHED }], false]);
  assert.equal(pending.content[0].text, `${RECALL_FIRST_LINE}\n\nCould not be searched, so nothing is known of what they hold:\n- Blabber (blabber): failed; ${NOT_ATTACHED}\n`);
  // The attach is confirmed: the same call is answered.
  release();
  await settle(); await settle();
  const confirmed = await ask('confirmed');
  assert.deepEqual([confirmed.details.groups.map(group => [group.id, group.hits.length]), confirmed.details.silent, f.nested().length], [[['blabber', 1]], [], 2]);
  assert.ok(confirmed.content[0].text.includes(`\n   ${DISTINCTIVE}\n`));
  assert.deepEqual(f.errors, []);
});

test('real Pi with both extensions, a change of room: no hit has a read line, the answer of the first room is withheld, and a search in the new room names each hit\'s room', { timeout: 60000 }, async t => {
  const f = await sessionWithBlabber(t, [SearchMode.Lexical]);
  await f.command(`enable ${ROOM}`);
  await f.post(ROOM, DISTINCTIVE);
  await f.post(OTHER_ROOM, 'The kestrel gateway of the performance hunt is another one.');
  const [first] = await f.turn([{ id: 'first', name: RECALL_TOOL, arguments: { query: 'kestrel gateway', sources: ['blabber'] } }]);
  /** The lines of the hits of an answer: each a number, then what the hit is. */
  const hitLines = result => result.content[0].text.split('\n').filter(line => /^\d+\. /.test(line)).map(line => line.replace(/^\d+\. /, '').replace(/: alice.*$/, ''));
  assert.deepEqual(hitLines(first), [`message #1 of room ${ROOM} (no read line: blabber's read takes no room)`]);
  assert.equal(first.content[0].text.includes('read:'), false);
  assert.deepEqual(first.details.groups[0].hits.map(hit => hit.read), [null]);
  await f.command(`enable ${OTHER_ROOM}`);
  // In the other room the tool's read shows that room: a read line of the first hit would have led here.
  const [read] = await f.turn([{ id: 'read', name: BLABBER_TOOL, arguments: { action: 'read', before: 2, limit: 1 } }]);
  assert.ok(read.content[0].text.includes('performance hunt') && !read.content[0].text.includes('quorum'), read.content[0].text);
  const [second] = await f.turn([{ id: 'second', name: RECALL_TOOL, arguments: { query: 'kestrel gateway', sources: ['blabber'] } }]);
  // The account is still a member of the first room, and a search covers every room of the account: the search of the
  // new membership finds both messages, each named with its own room, and neither with a read call.
  assert.deepEqual(hitLines(second).sort(), [`message #1 of room ${ROOM} (no read line: blabber's read takes no room)`, `message #1 of room ${OTHER_ROOM} (no read line: blabber's read takes no room)`]);
  assert.equal(second.content[0].text.includes('read:'), false);
  const request = await f.request();
  assertWithheld(resultIn(request, 'first'), 'the answer of the first room, under the new membership');
  assert.deepEqual(resultIn(request, 'second').content, second.content);
  assert.deepEqual(f.errors, []);
});

test('real Pi with both extensions, the context archive: an answer above the archive\'s threshold that holds a search\'s text is never archived, so that after Blabber is disabled neither context_recall nor recall finds the phrase', { timeout: 60000 }, async t => {
  const f = await sessionWithBlabber(t, [SearchMode.Lexical]);
  await f.command(`enable ${ROOM}`);
  await f.post(ROOM, DISTINCTIVE);
  // Seven messages of the room and the archive's notes: a mixed answer above the 4,096 characters from which the archive takes a result.
  for (let index = 0; index < 6; index++) await f.post(ROOM, `Note ${index} on the kestrel gateway: ${'the rollout of the gateway pool goes node by node and waits for the queue to drain '.repeat(3)}`);
  const [answer] = await f.turn([{ id: 'mixed', name: RECALL_TOOL, arguments: { query: 'kestrel gateway', sources: ['archive', 'blabber'], limit: 10 } }]);
  assert.ok(JSON.stringify(answer.content).length > 4096 && answer.content[0].text.includes(DISTINCTIVE), `${JSON.stringify(answer.content).length} characters`);
  assert.deepEqual(answer.details.forwarded.map(part => part.tool), ['blabber']);
  // Beside it an ordinary result of the same size and age, which the archive does take: the answer is passed over for its mark alone.
  const ordinary = `ORDINARY-OUTPUT ${'the tide tables of the outer harbour '.repeat(900)}`;
  f.manager.appendMessage(assistant([{ type: 'toolCall', id: 'ordinary', name: 'bash', arguments: { command: 'cat tides.txt' } }]));
  const ordinaryEntry = f.manager.appendMessage({ role: 'toolResult', toolCallId: 'ordinary', toolName: 'bash', content: [{ type: 'text', text: ordinary }], isError: false, timestamp: Date.now() });
  // Both age past the archive's recent boundary, and the session grows past its watermark.
  for (let turn = 0; turn < 8; turn++) f.manager.appendMessage(assistant([{ type: 'text', text: `Later working state ${turn}\n${'u'.repeat(24000)}` }]));
  await archive(f);
  const mixedEntry = f.manager.getBranch().find(each => each.type === 'message' && each.message.role === 'toolResult' && each.message.toolCallId === 'mixed');
  const archivedIds = f.manager.getBranch().filter(each => each.type === 'context_edit').map(each => each.targetId);
  assert.ok(archivedIds.includes(ordinaryEntry), 'the ordinary result of that age and size was archived at this boundary');
  assert.equal(archivedIds.includes(mixedEntry.id), false, 'the answer that holds a search\'s text was not');
  await f.command('disable');
  // The phrase is in no archive: the archive's own search and recall's search of the archive find nothing of it.
  const [found, literal, through] = await f.turn([
    { id: 'find', name: ARCHIVE_TOOL, arguments: { action: 'find', query: 'harbour quorum' } },
    { id: 'literal', name: ARCHIVE_TOOL, arguments: { action: 'find', query: 'quorum', mode: 'literal' } },
    { id: 'again', name: RECALL_TOOL, arguments: { query: 'harbour quorum', sources: ['archive'], limit: 10 } },
  ]);
  for (const result of [found, literal, through]) {
    assert.equal(result.isError, false, result.content[0].text);
    assert.equal(JSON.stringify([result.content, result.details]).includes('quorum at three nodes'), false, result.content[0].text);
  }
  assert.deepEqual(through.details.groups.flatMap(group => group.hits).filter(hit => /quorum/.test(`${hit.what} ${hit.excerpt}`)), []);
  // The archive does find what it holds: the ordinary result.
  const [control] = await f.turn([{ id: 'control', name: ARCHIVE_TOOL, arguments: { action: 'find', query: 'ORDINARY-OUTPUT', mode: 'literal' } }]);
  assert.ok(control.content[0].text.includes('ORDINARY-OUTPUT'), control.content[0].text);
  // And the request after the disable holds the answer withheld, where it still stands in the context.
  assertWithheld(resultIn(await f.request(), 'mixed'), 'the answer, in the context');
  assert.deepEqual(f.errors, []);
});

test('real Pi with both extensions, the context archive and a search of blabber itself: a long search result is never archived, so that after Blabber is disabled neither context_recall nor recall finds what it held', { timeout: 60000 }, async t => {
  const f = await sessionWithBlabber(t, [SearchMode.Lexical]);
  await f.command(`enable ${ROOM}`);
  await f.post(ROOM, DISTINCTIVE);
  for (let index = 0; index < 14; index++) await f.post(ROOM, `Note ${index} on the kestrel gateway: ${'the rollout of the gateway pool goes node by node and waits for the queue to drain '.repeat(4)}`);
  // The tool's own result, far above the 4,096 characters from which the archive takes a result.
  const [direct] = await f.turn([{ id: 'direct', name: BLABBER_TOOL, arguments: { action: 'search', query: 'kestrel gateway', limit: 50 } }]);
  assert.equal(direct.isError, false, direct.content[0].text);
  assert.ok(JSON.stringify(direct.content).length > 4096 && direct.content[0].text.includes(DISTINCTIVE), `${JSON.stringify(direct.content).length} characters`);
  assert.equal(direct.details.guarded, true);
  // Beside it an ordinary result of that age, which the archive does take.
  const ordinary = `ORDINARY-OUTPUT ${'the tide tables of the outer harbour '.repeat(900)}`;
  f.manager.appendMessage(assistant([{ type: 'toolCall', id: 'ordinary', name: 'bash', arguments: { command: 'cat tides.txt' } }]));
  const ordinaryEntry = f.manager.appendMessage({ role: 'toolResult', toolCallId: 'ordinary', toolName: 'bash', content: [{ type: 'text', text: ordinary }], isError: false, timestamp: Date.now() });
  for (let turn = 0; turn < 8; turn++) f.manager.appendMessage(assistant([{ type: 'text', text: `Later working state ${turn}\n${'u'.repeat(24000)}` }]));
  await archive(f);
  const directEntry = f.manager.getBranch().find(each => each.type === 'message' && each.message.role === 'toolResult' && each.message.toolCallId === 'direct');
  const archivedIds = f.manager.getBranch().filter(each => each.type === 'context_edit').map(each => each.targetId);
  assert.ok(archivedIds.includes(ordinaryEntry), 'the ordinary result of that age and size was archived at this boundary');
  assert.equal(archivedIds.includes(directEntry.id), false, 'the search result was not');
  await f.command('disable');
  const [found, literal, through] = await f.turn([
    { id: 'find', name: ARCHIVE_TOOL, arguments: { action: 'find', query: 'harbour quorum' } },
    { id: 'literal', name: ARCHIVE_TOOL, arguments: { action: 'find', query: 'quorum', mode: 'literal' } },
    { id: 'again', name: RECALL_TOOL, arguments: { query: 'harbour quorum', sources: ['archive'], limit: 10 } },
  ]);
  for (const result of [found, literal, through]) {
    assert.equal(result.isError, false, result.content[0].text);
    assert.equal(JSON.stringify([result.content, result.details]).includes('quorum at three nodes'), false, result.content[0].text);
    assert.equal(JSON.stringify([result.content, result.details]).includes('waits for the queue to drain'), false, result.content[0].text);
  }
  const [control] = await f.turn([{ id: 'control', name: ARCHIVE_TOOL, arguments: { action: 'find', query: 'ORDINARY-OUTPUT', mode: 'literal' } }]);
  assert.ok(control.content[0].text.includes('ORDINARY-OUTPUT'), control.content[0].text);
  // In the context, where it stayed, Blabber's handler withholds it.
  assert.deepEqual(resultIn(await f.request(), 'direct').content, WITHHELD);
  assert.deepEqual(f.errors, []);
});

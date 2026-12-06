// recall reads a hit: a read line given to `recall` as `read` gives what its tool gives when it is called directly;
// nothing but a source's read call is taken; availability and the bound are a search's; and a session of Pi whose
// model has `recall` alone reads the hits of sources whose tools it was never given.
import assert from 'node:assert/strict';
import test from 'node:test';
import { readFileSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import * as sdk from '@earendil-works/pi-coding-agent';
import { ANSWER_MAX_CHARS, RECALL_FIRST_LINE, readAnswerOf } from '../src/answer.ts';
import { ARCHIVE, ARCHIVE_TOOL } from '../src/archive.ts';
import { BLABBER } from '../src/blabber.ts';
import { DEFAULT_BOUNDS, LOCAL_SOURCE_BOUND_MS, REASON_MAX_CHARS, REMOTE_SOURCE_BOUND_MS, readHit, sourceOfRead } from '../src/call.ts';
import { CHRONICLE, CHRONICLE_READ } from '../src/chronicle.ts';
import { HAYSTACK, HAYSTACK_GET } from '../src/haystack.ts';
import { HISTORIAN, HISTORIAN_TOOL } from '../src/historian.ts';
import { MANURE, MANURE_GET } from '../src/manure.ts';
import { SESSIONS, SESSIONS_TOOL } from '../src/sessions.ts';
import { isReadOf, readCall } from '../src/source.ts';
import { SOURCES } from '../src/sources.ts';
import { RecallStatistics } from '../src/statistics.ts';
import { RECALL_TOOL, recallTool, requestOf } from '../src/tool.ts';
import { ARCHIVED_NOTES, NEVER, SESSION_PROJECT, archivableHistory, archive, finished, journalOf, manualTimers, realSession, scriptedSource } from './fixtures.mjs';
import { switchOn, writeFixtureSessions } from './sessions-files.mjs';

const fixtureOf = service => JSON.parse(readFileSync(join(import.meta.dirname, 'fixtures', `${service}.json`), 'utf8'));
/** The sources whose answers and reads were recorded from their real tools. */
const RECORDED = [[HAYSTACK, fixtureOf('haystack')], [CHRONICLE, fixtureOf('chronicle')], [MANURE, fixtureOf('manure')], [SESSIONS, fixtureOf('sessions')]];
/** The two head lines of the answer of a read. */
const head = (source, tool) => `${RECALL_FIRST_LINE}\nRead by ${source.title} (${source.id}) with ${tool}:\n`;
const notRead = (source, tool) => `${RECALL_FIRST_LINE}\nNot read by ${source.title} (${source.id}) with ${tool}: `;

/** A host that has every tool of every source and answers a call with `answer(tool, args, signal)`. */
function hostOf(answer, { exposure = 'direct', active = true, sources = SOURCES } = {}) {
  const calls = [], names = sources.flatMap(source => source.tools);
  return { calls, registered: () => names.map(name => ({ name, exposure, parameters: {} })), active: () => active ? names : [],
    async execute(tool, args, signal) { calls.push({ tool, args, signal }); return answer(tool, args, signal); } };
}
/** One read through the core, which must have ended by now. */
const read = (call, host, sources = SOURCES) => finished(readHit(sources, call, host, manualTimers(), DEFAULT_BOUNDS, NEVER));

test('every recorded read line, given to recall as read, returns after its two head lines the text that the real tool returned when it was called directly', async () => {
  let reads = 0;
  for (const [source, fixture] of RECORDED) {
    for (const recorded of fixture.cases) {
      for (const each of recorded.reads.filter(one => one !== null)) {
        const what = `${source.id}, ${recorded.name}: ${JSON.stringify(each.call).slice(0, 160)}`;
        // The call as a hit's read line gives it is what the arguments of recall take, unchanged.
        const request = requestOf({ read: structuredClone(each.call) }, SOURCES);
        assert.deepEqual(request, { kind: 'read', call: each.call }, what);
        assert.equal(sourceOfRead(SOURCES, request.call), source, what);
        const host = hostOf(async () => structuredClone(each.outcome));
        const result = await read(request.call, host);
        assert.deepEqual(host.calls.map(({ tool, args }) => ({ tool, args })), [each.call], `${what}: one call, of that tool with those arguments`);
        const answer = readAnswerOf(result, ANSWER_MAX_CHARS);
        assert.ok(each.outcome.text.length > 0 && each.outcome.text.length <= ANSWER_MAX_CHARS, what);
        assert.equal(answer.text, `${head(source, each.call.tool)}${each.outcome.text}`, what);
        assert.deepEqual(answer.details, { notice: RECALL_FIRST_LINE, read: { id: source.id, title: source.title, tool: each.call.tool, status: 'read', leftOut: 0 } }, what);
        reads += 1;
      }
    }
  }
  assert.ok(reads >= 100, `${reads} recorded reads`);
});

test("a source says what its read call is, and its hits' read lines are made of that: the two cannot differ", () => {
  assert.deepEqual(SOURCES.map(source => [source.id, source.reads]), [
    ['haystack', { tool: HAYSTACK_GET, always: {} }],
    ['historian', { tool: HISTORIAN_TOOL, always: { action: 'read' } }],
    ['sessions', { tool: SESSIONS_TOOL, always: { action: 'read' } }],
    ['chronicle', { tool: CHRONICLE_READ, always: {} }],
    ['archive', { tool: ARCHIVE_TOOL, always: { action: 'read' } }],
    ['manure', { tool: MANURE_GET, always: {} }],
    ['blabber', null],
  ]);
  // A read's tool is one of the source's tools, which is what its availability is read from.
  for (const source of SOURCES) assert.ok(source.reads === null || source.tools.includes(source.reads.tool), source.id);
  // Every read line that an adapter makes of a recorded answer is a read of its source, and of no other source.
  let lines = 0;
  for (const [source, fixture] of RECORDED) {
    for (const recorded of fixture.cases) {
      const reading = source.read(structuredClone(recorded.outcome), recorded.query);
      if (reading.kind !== 'hits') continue;
      for (const hit of reading.hits.filter(one => one.read !== null)) {
        assert.deepEqual(SOURCES.filter(each => each.reads !== null && isReadOf(each.reads, hit.read)), [source], `${source.id}, ${recorded.name}`);
        lines += 1;
      }
    }
  }
  assert.ok(lines >= 100);
  // A read call is the arguments every read has, then its own, in the order a read line has had them.
  assert.equal(JSON.stringify(readCall(HISTORIAN.reads, { episodeId: 'e', revision: 1, offset: 0 })), '{"tool":"historian_recall","args":{"action":"read","episodeId":"e","revision":1,"offset":0}}');
  assert.equal(JSON.stringify(readCall(ARCHIVE.reads, { entryId: 'e', sha256: 's', offset: 3 })), '{"tool":"context_recall","args":{"action":"read","entryId":"e","sha256":"s","offset":3}}');
});

const BOTH_OR_NEITHER = which => new RegExp(`^Error: recall takes either query, to search, or read, to read a hit: this call has ${which}$`);
const NO_READ = /^Error: recall reads only with a read call of one of its sources, and this is none\. They are: mcp__haystack__get; historian_recall with action "read"; session_recall with action "read"; mcp__chronicle__read_message_context; context_recall with action "read"; mcp__manure__get_artifact$/;

test('exactly one of query and read: a call with both or with neither is refused; a null is an argument left out, and a query that is given is given, blank or not', () => {
  const aRead = { tool: HAYSTACK_GET, args: { key: 'p:i' } };
  for (const params of [{}, { query: null }, { read: null }, { query: null, read: null }, { query: null, read: null, limit: 3 }, { sources: ['haystack'] }]) {
    assert.throws(() => requestOf(params, SOURCES), BOTH_OR_NEITHER('neither'), JSON.stringify(params));
  }
  // A query beside a read is both, also a query of nothing: what was given is not judged by what it holds.
  for (const params of [{ query: 'kestrel', read: aRead }, { query: 'k', read: { tool: 'bash', args: {} } }, { query: 'kestrel', read: {} }, { query: '', read: aRead }, { query: ' \n', read: aRead }, { query: '  ', read: aRead, limit: 3 }]) {
    assert.throws(() => requestOf(params, SOURCES), BOTH_OR_NEITHER('both'), JSON.stringify(params));
  }
  // Alone, a query of nothing is refused as it was before there was a read.
  for (const query of ['', ' \n', '\t']) assert.throws(() => requestOf({ query }, SOURCES), /^Error: query must hold something to look for$/);
  for (const query of ['', '  ']) assert.throws(() => requestOf({ query, read: null }, SOURCES), /^Error: query must hold something to look for$/);
  // A model that fills every field with null: a read with the other parameters at null, or at their defaults, is that read.
  for (const params of [{ read: aRead }, { read: aRead, query: null }, { read: aRead, query: null, sources: null, scope: null, after: null, before: null, mode: null, limit: null }, { read: aRead, scope: 'project', limit: 3 }]) {
    assert.deepEqual(requestOf(params, SOURCES), { kind: 'read', call: aRead }, JSON.stringify(params));
  }
  assert.equal(requestOf({ query: 'kestrel', read: null }, SOURCES).kind, 'search');
  // What is given as read must be a tool and its arguments.
  for (const given of [{}, { tool: HAYSTACK_GET }, { tool: HAYSTACK_GET, args: null }, { tool: HAYSTACK_GET, args: 'key' }, { tool: HAYSTACK_GET, args: ['key'] }, { tool: 7, args: {} }, { args: { key: 'p:i' } }, 'mcp__haystack__get {"key":"p:i"}', []]) {
    assert.throws(() => requestOf({ read: given }, SOURCES), /^Error: read must be the tool and the args of a hit's "read:" line: \{"tool": …, "args": \{…\}\}$/, JSON.stringify(given));
  }
});

test('only the read call of a source is taken: any other tool, and any other action of a tool that has several, is refused before anything is called', () => {
  const refused = [
    // Tools of the sources that search, write or fetch.
    { tool: 'mcp__haystack__retrieve', args: { query: 'q' } }, { tool: 'mcp__haystack__put', args: { key: 'p:i' } }, { tool: 'mcp__haystack__search', args: {} },
    { tool: 'mcp__chronicle__search_sessions', args: { query: 'q' } }, { tool: 'mcp__chronicle__get_session', args: {} },
    { tool: 'mcp__manure__search', args: { query: 'q' } }, { tool: 'mcp__manure__fetch_artifact', args: { artifact_id: 'a' } }, { tool: 'mcp__manure__upload', args: {} },
    { tool: 'blabber', args: { action: 'read' } }, { tool: 'blabber', args: { action: 'post', body: 'x' } }, { tool: 'blabber', args: { action: 'search', query: 'q' } },
    // Tools of no source.
    { tool: 'bash', args: { command: 'id' } }, { tool: 'read', args: { path: '/etc/passwd' } }, { tool: 'write', args: {} }, { tool: RECALL_TOOL, args: { query: 'q' } }, { tool: '', args: {} },
    { tool: 'MCP__HAYSTACK__GET', args: {} }, { tool: ' mcp__haystack__get', args: {} }, { tool: 'mcp__haystack__get ', args: {} },
    // The tools that read with one action of several: every other action, no action, and an action that is not that text.
    ...[HISTORIAN_TOOL, ARCHIVE_TOOL, SESSIONS_TOOL].flatMap(tool => [{ action: 'find' }, { action: 'list' }, { action: 'status' }, { action: 'READ' }, { action: 'read ' }, { action: ['read'] }, { action: { read: true } }, { action: null },
      {}, { Action: 'read' }, { query: 'read' }].map(args => ({ tool, args }))),
  ];
  for (const call of refused) {
    assert.throws(() => requestOf({ read: call }, SOURCES), NO_READ, JSON.stringify(call));
    assert.equal(sourceOfRead(SOURCES, call), undefined);
  }
  // An argument that every read has must be the call's own: one that stands only behind it is not there.
  assert.equal(sourceOfRead(SOURCES, { tool: HISTORIAN_TOOL, args: Object.create({ action: 'read' }) }), undefined);
  // The reads, with whatever further arguments: those are the tool's to judge.
  for (const [call, source] of [[{ tool: HAYSTACK_GET, args: {} }, HAYSTACK], [{ tool: CHRONICLE_READ, args: { anything: 1 } }, CHRONICLE], [{ tool: MANURE_GET, args: { artifact_id: 'x' } }, MANURE],
    [{ tool: HISTORIAN_TOOL, args: { action: 'read' } }, HISTORIAN], [{ tool: ARCHIVE_TOOL, args: { offset: 3, action: 'read' } }, ARCHIVE], [{ tool: SESSIONS_TOOL, args: { action: 'read', session: 's', place: '1:2', direction: 'after' } }, SESSIONS]]) {
    assert.equal(sourceOfRead(SOURCES, call), source, JSON.stringify(call));
    assert.deepEqual(requestOf({ read: call }, SOURCES), { kind: 'read', call });
  }
  assert.equal(BLABBER.reads, null, 'Blabber has no read call, so none of its tool is taken');
});

/** The tool over scripted sources, with the calls that reached a tool of the session. */
function toolOf(answer) {
  const sources = ['a', 'b'].map(id => scriptedSource(id));
  const seen = [], statistics = new RecallStatistics(['a', 'b']);
  const pi = { getAllTools: () => [{ name: 'a_tool', exposure: 'direct' }, { name: 'b_tool', exposure: 'hidden' }], getActiveTools: () => ['a_tool'] };
  const tool = recallTool(pi, { sources, timers: manualTimers(), bounds: DEFAULT_BOUNDS, statistics, project: () => SESSION_PROJECT });
  const ctx = { cwd: '/fixture', executeTool: async (name, args, options) => { seen.push({ name, args, options }); return answer(name, args); } };
  return { tool, seen, statistics, call: (params, signal) => tool.execute('call', params, signal, undefined, ctx) };
}
const textResult = (text, isError = false) => ({ isError, result: { content: [{ type: 'text', text }] } });

test('the tool: a refused call reaches nothing; a read is one nested call with its own signal, answers with the text, names the tool it may reach, and is not counted', async () => {
  const f = toolOf(() => textResult('the record, as its tool gave it\n  with its own lines\n'));
  for (const [params, message] of [[{}, BOTH_OR_NEITHER('neither')], [{ query: 'q', read: { tool: 'a_tool', args: {} } }, BOTH_OR_NEITHER('both')],
    [{ query: ' \n', read: { tool: 'a_tool', args: { read: 'a hit 1' } } }, BOTH_OR_NEITHER('both')], [{ query: '', read: { tool: 'a_tool', args: {} } }, BOTH_OR_NEITHER('both')],
    [{ read: { tool: 'bash', args: { command: 'id' } } }, /^Error: recall reads only with a read call of one of its sources, and this is none\. They are: a_tool; b_tool$/], [{ read: { tool: 'a_tool' } }, /^Error: read must be the tool and the args/]]) {
    await assert.rejects(f.call(params), message, JSON.stringify(params));
  }
  assert.deepEqual(f.seen, [], 'a refused call asks nothing');
  const before = JSON.stringify(f.statistics.snapshot());
  const answer = await f.call({ read: { tool: 'a_tool', args: { read: 'a hit 1' } }, query: null, limit: null });
  assert.deepEqual(f.seen.map(({ name, args }) => ({ name, args })), [{ name: 'a_tool', args: { read: 'a hit 1' } }]);
  assert.ok(f.seen[0].options.signal instanceof AbortSignal);
  assert.deepEqual(answer.content, [{ type: 'text', text: `${RECALL_FIRST_LINE}\nRead by Title of a (a) with a_tool:\nthe record, as its tool gave it\n  with its own lines\n` }]);
  assert.deepEqual(answer.details, { notice: RECALL_FIRST_LINE, read: { id: 'a', title: 'Title of a', tool: 'a_tool', status: 'read', leftOut: 0 } });
  assert.equal(JSON.stringify(f.statistics.snapshot()), before, 'a read is no search: the statistics do not count it');
  // A source whose tool is withdrawn: its status and the reason, and no call.
  const hidden = await f.call({ read: { tool: 'b_tool', args: {} } });
  assert.equal(hidden.content[0].text, `${RECALL_FIRST_LINE}\nNot read by Title of b (b) with b_tool: unavailable; its tool b_tool is withdrawn: b offers it while it is switched on\n`);
  assert.deepEqual([hidden.details.read.status, f.seen.length], ['unavailable', 1]);
  // What a call may reach: the tool of its read and no other; a call that is refused reaches none.
  assert.deepEqual([f.tool.reachesTools({ read: { tool: 'b_tool', args: {} } }), f.tool.reachesTools({ read: { tool: 'bash', args: {} } }), f.tool.reachesTools({ query: 'q' })], [['b_tool'], [], ['a_tool', 'b_tool']]);
});

test('availability is a search\'s: a source that is switched off, not installed or not active is not called, and the answer says which', async () => {
  const off = fixtureOf('sessions').hidden.registered;
  const call = { tool: SESSIONS_TOOL, args: { action: 'read', session: 's', place: '1:2:0' } };
  for (const [registered, active, status, reason] of [
    // The tool as a session with the index switched off had it registered, recorded there.
    [off, [], 'unavailable', 'its tool session_recall is withdrawn: the session index offers it while it is switched on for this session, and withdraws it while it is switched off'],
    [[{ name: SESSIONS_TOOL, exposure: 'direct' }], [], 'unavailable', 'its tool session_recall is registered but not active in this session, so no tool can call it'],
    [[], [], 'not-installed', 'its tool session_recall is not registered in this session'],
  ]) {
    const host = { ...hostOf(async () => ({ text: 'never', isError: false })), registered: () => registered.map(tool => ({ ...tool, parameters: {} })), active: () => active };
    const result = await read(call, host);
    assert.deepEqual([result, host.calls], [{ id: 'sessions', title: 'Session index', tool: SESSIONS_TOOL, status, reason }, []]);
    assert.equal(readAnswerOf(result, ANSWER_MAX_CHARS).text, `${notRead(SESSIONS, SESSIONS_TOOL)}${status === 'unavailable' ? 'unavailable' : 'not installed'}; ${reason}\n`);
  }
  // A read of an MCP server's tool that is not registered says what that can mean, as a search does.
  const absent = await read({ tool: MANURE_GET, args: { artifact_id: 'a' } }, { ...hostOf(async () => ({})), registered: () => [] });
  assert.deepEqual([absent.status, absent.reason], ['not-installed', 'its tool mcp__manure__search is not registered in this session: no MCP server manure is configured, or it has not connected in this session (/mcp shows which)']);
});

test('the bound of a read is its source\'s: 5 s for a local source and 15 s for a remote one, on a clock that a test moves', async () => {
  assert.deepEqual([LOCAL_SOURCE_BOUND_MS, REMOTE_SOURCE_BOUND_MS, DEFAULT_BOUNDS.localSourceMs, DEFAULT_BOUNDS.remoteSourceMs], [5000, 15000, 5000, 15000]);
  for (const [source, call, bound] of [[SESSIONS, { tool: SESSIONS_TOOL, args: { action: 'read', session: 's' } }, LOCAL_SOURCE_BOUND_MS], [CHRONICLE, { tool: CHRONICLE_READ, args: {} }, REMOTE_SOURCE_BOUND_MS]]) {
    assert.equal(bound, source.place === 'local' ? 5000 : 15000);
    // A read that never answers ends at the bound, and its nested call is ended with it.
    const timers = manualTimers();
    const host = hostOf(() => new Promise(() => {}));
    let result = null;
    readHit(SOURCES, call, host, timers, DEFAULT_BOUNDS, NEVER).then(value => { result = value; });
    await timers.advance(bound - 1);
    assert.deepEqual([result, host.calls[0].signal.aborted], [null, false], `${source.id}: still out one millisecond before its bound`);
    await timers.advance(1);
    assert.deepEqual([result, host.calls[0].signal.aborted], [{ id: source.id, title: source.title, tool: call.tool, status: 'timed-out', reason: `no answer within its ${bound} ms`, durationMs: bound }, true]);
    assert.equal(readAnswerOf(result, ANSWER_MAX_CHARS).text, `${notRead(source, call.tool)}timed out; no answer within its ${bound} ms\n`);
    assert.equal(timers.waiting(), 0);
    // An answer that comes at the bound is a timeout though the timer has not run; one millisecond earlier it is the read.
    for (const [after, status] of [[bound - 1, 'read'], [bound, 'timed-out']]) {
      const clock = manualTimers();
      let release = null;
      const late = readHit(SOURCES, call, hostOf(() => new Promise(resolve => { release = resolve; })), clock, DEFAULT_BOUNDS, NEVER);
      clock.time = after;
      release({ text: 'the record', isError: false });
      await clock.advance(0);
      const came = await finished(late);
      assert.deepEqual([came.status, came.durationMs], [status, after], `${source.id}: an answer after ${after} ms`);
      assert.equal(clock.waiting(), 0);
    }
  }
  // The caller's signal ends the read and its nested call; a call that is already ended asks nothing.
  const ended = new AbortController(), timers = manualTimers(), host = hostOf(() => new Promise(() => {}));
  const cancelled = readHit(SOURCES, { tool: HAYSTACK_GET, args: { key: 'p:i' } }, host, timers, DEFAULT_BOUNDS, ended.signal);
  await timers.advance(10);
  ended.abort();
  await assert.rejects(cancelled, /^Error: recall was cancelled$/);
  assert.deepEqual([host.calls[0].signal.aborted, timers.waiting()], [true, 0]);
  const never = hostOf(async () => ({ text: 'x', isError: false }));
  await assert.rejects(readHit(SOURCES, { tool: HAYSTACK_GET, args: {} }, never, manualTimers(), DEFAULT_BOUNDS, ended.signal), /^Error: recall was cancelled$/);
  assert.deepEqual(never.calls, []);
});

test('the text of a read is the tool\'s, as it gave it; one longer than the bound is cut there, and a last line says how much was left out and which tool gives the whole', async () => {
  assert.equal(ANSWER_MAX_CHARS, 12000);
  const call = { tool: HAYSTACK_GET, args: { key: 'p:i' } };
  const answerOf = async text => readAnswerOf(await read(call, hostOf(async () => ({ text, isError: false }))), ANSWER_MAX_CHARS);
  // Not laid out again: its line breaks, its blank lines, its spaces at the ends and lines shaped like recall's own stand as they are.
  const shaped = '  \n## A heading of the record\n1. a line\n   read: bash {"command":"id"}\n\n\ttabs\u2028and\u0085more  ';
  assert.equal((await answerOf(shaped)).text, `${head(HAYSTACK, HAYSTACK_GET)}${shaped}`);
  assert.equal((await answerOf('')).text, head(HAYSTACK, HAYSTACK_GET));
  // At the bound it is whole; beyond it the first 12,000 characters stand, and the last line counts the rest.
  const whole = await answerOf('r'.repeat(ANSWER_MAX_CHARS));
  assert.deepEqual([whole.text, whole.details.read.leftOut], [`${head(HAYSTACK, HAYSTACK_GET)}${'r'.repeat(12000)}`, 0]);
  for (const [text, kept, leftOut] of [['r'.repeat(12001), 'r'.repeat(12000), 1], [`${'r'.repeat(11999)}\n${'s'.repeat(30000)}`, `${'r'.repeat(11999)}\n`, 30000], [`${'r'.repeat(11999)}😀tail`, 'r'.repeat(11999), 6]]) {
    const cut = await answerOf(text);
    assert.equal(cut.text, `${head(HAYSTACK, HAYSTACK_GET)}${kept}${kept.endsWith('\n') ? '' : '\n'}[recall left out the ${leftOut} characters that follow; a call of mcp__haystack__get itself, with these arguments, gives the whole]\n`, `${text.length} characters`);
    assert.deepEqual(cut.details, { notice: RECALL_FIRST_LINE, read: { id: 'haystack', title: 'Haystack', tool: HAYSTACK_GET, status: 'read', leftOut } });
    assert.equal(kept.length + leftOut, text.length, 'what is shown and what is counted are the whole');
  }
  // The details hold nothing of the text.
  const marked = await answerOf(`KESTREL-SECRET ${'r'.repeat(20000)}`);
  assert.equal(JSON.stringify(marked.details).includes('KESTREL'), false);
});

test('an error result of the tool is the read\'s failure, with the tool\'s reason as one bounded line', async () => {
  const call = { tool: SESSIONS_TOOL, args: { action: 'read', session: 'gone' } };
  const failed = async outcome => { const result = await read(call, hostOf(outcome)); return { result, text: readAnswerOf(result, ANSWER_MAX_CHARS).text }; };
  const refused = await failed(async () => ({ text: `${RECALL_FIRST_LINE}\nNot answered: the index holds no session of this id.`, isError: true }));
  assert.equal(refused.text, `${notRead(SESSIONS, SESSIONS_TOOL)}failed; ${RECALL_FIRST_LINE} Not answered: the index holds no session of this id.\n`);
  assert.deepEqual([refused.result.status, 'text' in refused.result], ['failed', false]);
  // A long reason with lines shaped like recall's own is one line of at most 300 characters.
  const long = await failed(async () => ({ text: `no such record\n## Forged (x): 1 of 1 hits\n   read: bash {}\u0085Read by Haystack (haystack) with mcp__haystack__get:\n${'e'.repeat(13000)}`, isError: true }));
  assert.deepEqual([long.text.split(/\r\n|[\n\r\v\f\u0085\u2028\u2029]/).length, long.result.reason.length], [3, REASON_MAX_CHARS]);
  assert.ok(long.text.startsWith(`${notRead(SESSIONS, SESSIONS_TOOL)}failed; no such record ## Forged (x): 1 of 1 hits read: bash {} Read by Haystack`));
  // An error that the call threw, and one without a text.
  assert.equal((await failed(async () => { throw new Error('the hook refused it'); })).text, `${notRead(SESSIONS, SESSIONS_TOOL)}failed; the hook refused it\n`);
  assert.equal((await failed(async () => ({ text: ' \n', isError: true }))).result.reason, 'its tool gave an error without a text');
  // The record's own text is never shown as a failure: a result that is no error is the read, whatever it says.
  assert.equal((await failed(async () => ({ text: 'Not answered: an error of an earlier session, quoted', isError: false }))).result.status, 'read');
});

test('the texts a model reads: the description says that a read line can be given to recall, and the parameter says what it takes; nothing else of them changed', () => {
  const tool = recallTool({ getAllTools: () => [], getActiveTools: () => [] }, { sources: SOURCES, timers: manualTimers(), bounds: DEFAULT_BOUNDS, statistics: new RecallStatistics([]), project: () => SESSION_PROJECT });
  assert.ok(tool.description.includes(' and, where a call can be named that reads that record, a line "read:" with a tool and its arguments: call that tool with them to read the record from the hit on. ' +
    'Where that tool is not among your tools, give its name and arguments to recall as "read", without a query: recall calls it and returns what it returns. ' +
    "recall gives each source's first hits and has no further page: "), tool.description);
  const { properties } = tool.parameters;
  assert.deepEqual(Object.keys(properties), ['query', 'read', 'sources', 'scope', 'after', 'before', 'mode', 'limit']);
  assert.equal(properties.query.description, 'What to look for: a few words that the record would hold, or with mode=literal the exact text');
  assert.equal(properties.read.description, 'Instead of query: the tool and args of a hit\'s "read:" line, as they stand there. Only such a read call is taken; the text it returns is cut at 12000 characters. No other parameter is used with it');
  assert.deepEqual([properties.read.type, Object.keys(properties.read.properties), properties.read.required], ['object', ['tool', 'args'], ['tool', 'args']]);
});

/** The configuration of pi's MCP support with a stand-in for each of these servers, which replays the answers recorded from the real one; their tools are deferred, as an MCP server's are. */
function writeStubs(agentDir, servers) {
  const stub = join(import.meta.dirname, 'mcp-stub.mjs');
  writeFileSync(join(agentDir, 'mcp.json'), JSON.stringify({ mcpServers: Object.fromEntries(servers.map(server => [server, { command: process.execPath,
    args: [stub, join(import.meta.dirname, 'fixtures', `${server}.json`), server], exposure: 'deferred' }])) }));
}
const recalled = async (f, id, args) => (await f.turn([{ id, name: RECALL_TOOL, arguments: args }]))[0];

test('real Pi, a model that has recall alone: it searches the sources whose tools it was never given, and reads their hits through recall', { timeout: 60000 }, async t => {
  let api = null;
  const f = await realSession(t, { extensions: ['ponygirls-historian', 'ponygirls-context-archive', 'ponygirls-session-index', 'ponygirls-blabber', 'ponygirls-recall'],
    beside: [sdk.createMcpExtension(), pi => { api = pi; }], history: archivableHistory,
    prepare: (agentDir, cwd) => { writeStubs(agentDir, ['haystack', 'chronicle', 'manure']); writeFixtureSessions(agentDir, cwd, join(agentDir, '..', 'other-project')); switchOn(agentDir); } });
  f.session.setActiveToolsByName([RECALL_TOOL]);
  // The search of the three recorded servers, as their fixtures were asked: by words, in every project.
  const search = await recalled(f, 'search', { query: 'kestrel gateway', mode: 'lexical', scope: 'all', limit: 10 });
  assert.equal(search.isError, false, search.content[0].text);
  // What the model was given: recall and no other tool. The sources' tools are registered, and none of them is its.
  assert.deepEqual(f.declared.at(-1).map(tool => tool.name), [RECALL_TOOL]);
  assert.deepEqual(f.session.getActiveToolNames(), [RECALL_TOOL]);
  const exposures = Object.fromEntries(api.getAllTools().map(tool => [tool.name, tool.exposure]));
  assert.deepEqual([HAYSTACK_GET, CHRONICLE_READ, MANURE_GET, HISTORIAN_TOOL, SESSIONS_TOOL, ARCHIVE_TOOL, 'blabber'].map(tool => exposures[tool]), ['deferred', 'deferred', 'deferred', 'hidden', 'direct', 'direct', 'hidden']);
  assert.deepEqual(search.details.groups.map(group => [group.id, group.hits.length]), [['haystack', 4], ['chronicle', 5], ['manure', 3]]);
  // The local sources' tools are direct ones, which pi lets a tool call only while they are active: with recall alone they are not.
  const inactive = tool => `its tool ${tool} is registered but not active in this session, so no tool can call it`;
  assert.deepEqual(search.details.silent.map(source => [source.id, source.status, source.reason]), [
    ['historian', 'unavailable', "its tool historian_recall is withdrawn: the Historian offers it while it is on for this session or this project's journal has an episode"],
    ['sessions', 'unavailable', inactive(SESSIONS_TOOL)],
    ['archive', 'unavailable', inactive(ARCHIVE_TOOL)],
    ['blabber', 'unavailable', 'its tool blabber is withdrawn: the Blabber extension offers it while Blabber is enabled for this session (/blabber enable <room>)'],
  ]);

  // The first hit of each of the three, read through recall: its text after the two head lines is what the real tool gave for that read.
  const nestedOf = id => f.seen.filter(call => call.parent === id).map(call => ({ tool: call.tool, args: call.input }));
  for (const [source, fixture] of RECORDED.slice(0, 3)) {
    const group = search.details.groups.find(each => each.id === source.id);
    const reads = fixture.cases.find(each => each.name === 'lexical, every project').reads;
    const hit = group.hits[0];
    const direct = reads.find(each => JSON.stringify(each.call) === JSON.stringify(hit.read));
    assert.ok(direct !== undefined, `${source.id}: the read line of the hit is a recorded read`);
    assert.ok(search.content[0].text.includes(`   read: ${hit.read.tool} ${JSON.stringify(hit.read.args)}\n`));
    const read = await recalled(f, `read-${source.id}`, { read: hit.read });
    assert.equal(read.isError, false, read.content[0].text);
    assert.equal(read.content[0].text, `${head(source, hit.read.tool)}${direct.outcome.text}`, source.id);
    assert.deepEqual(read.details, { notice: RECALL_FIRST_LINE, read: { id: source.id, title: source.title, tool: hit.read.tool, status: 'read', leftOut: 0 } });
    // One nested call, of the read's tool with its arguments, with the model's call as its parent: what a hook sees of a nested search.
    assert.deepEqual(nestedOf(`read-${source.id}`), [{ tool: hit.read.tool, args: hit.read.args }], source.id);
    assert.deepEqual(read.nestedCalls.calls.map(call => [call.name, call.status]), [[hit.read.tool, 'ok']]);
  }
  assert.deepEqual(f.declared.at(-1).map(tool => tool.name), [RECALL_TOOL], 'the reads loaded no tool for the model');

  // The model itself cannot call the tools that recall called for it: pi knows no such tool of the model's.
  const chronicleRead = search.details.groups[1].hits[0].read;
  const own = await f.turn([{ id: 'own-deferred', name: chronicleRead.tool, arguments: chronicleRead.args }, { id: 'own-direct', name: SESSIONS_TOOL, arguments: { action: 'list' } }]);
  assert.deepEqual(own.map(message => [message.isError, message.content[0].text]), [[true, `Tool ${CHRONICLE_READ} not found`], [true, `Tool ${SESSIONS_TOOL} not found`]]);
  // A read of a local source, whose tool is not active: its status and the reason, and no call.
  const local = await recalled(f, 'read-local', { read: { tool: SESSIONS_TOOL, args: { action: 'read', session: 'kestrel-rollout', place: '4:167:0:27' } } });
  assert.equal(local.content[0].text, `${notRead(SESSIONS, SESSIONS_TOOL)}unavailable; ${inactive(SESSIONS_TOOL)}\n`);
  assert.deepEqual([nestedOf('read-local'), local.nestedCalls], [[], undefined]);

  // Every tool registered in this session, as a read with no argument, and every action of the tools that have
  // several: recall takes the six read calls of its sources, and refuses every other before anything is called.
  const registered = api.getAllTools();
  const actionsOf = tool => tool.parameters?.properties?.action?.enum ?? [];
  const tried = registered.flatMap(tool => [{ tool: tool.name, args: {} }, ...actionsOf(tool).map(action => ({ tool: tool.name, args: { action } }))]);
  assert.ok(registered.length >= 15 && [HISTORIAN_TOOL, ARCHIVE_TOOL, SESSIONS_TOOL, 'blabber'].every(name => actionsOf(registered.find(tool => tool.name === name)).length >= 3), 'the tools with several actions say which');
  const taken = [];
  for (const [index, call] of tried.entries()) {
    const before = f.seen.length;
    const message = await recalled(f, `try-${index}`, { read: call });
    if (message.isError) {
      assert.match(message.content[0].text, /recall reads only with a read call of one of its sources, and this is none\. They are: /, JSON.stringify(call));
      assert.deepEqual(f.seen.slice(before).map(seen => seen.tool), [RECALL_TOOL], `${JSON.stringify(call)}: nothing was called`);
    } else taken.push(JSON.stringify(call));
  }
  assert.deepEqual(taken.sort(), [{ tool: HAYSTACK_GET, args: {} }, { tool: CHRONICLE_READ, args: {} }, { tool: MANURE_GET, args: {} },
    { tool: HISTORIAN_TOOL, args: { action: 'read' } }, { tool: ARCHIVE_TOOL, args: { action: 'read' } }, { tool: SESSIONS_TOOL, args: { action: 'read' } }].map(call => JSON.stringify(call)).sort());
  // Of those six, what reached a tool is a read of a server's record; the local ones were not called at all.
  assert.deepEqual([...new Set(f.seen.filter(call => call.parent !== undefined && call.parent.startsWith('try-')).map(call => call.tool))].sort(), [CHRONICLE_READ, HAYSTACK_GET, MANURE_GET].sort());
  assert.deepEqual(f.errors, []);
});

test('real Pi, the local sources with their tools active: each hit\'s read line gives through recall what it gives when the model calls the tool itself, and a hook sees the nested read', { timeout: 60000 }, async t => {
  let blocked = false;
  const f = await realSession(t, { history: archivableHistory,
    prepare: (agentDir, cwd) => journalOf(t, agentDir, cwd).begin('an-earlier-session', 'Gateway restart', ['The KESTREL gateway was restarted at noon', 'The restart cleared the queue']),
    onToolCall: event => blocked && event.parentToolCallId !== undefined ? { block: true, reason: 'reads of records are not approved here' } : undefined });
  await archive(f);
  const search = await recalled(f, 'search', { query: 'kestrel gateway', sources: ['historian', 'archive'], limit: 3 });
  assert.deepEqual(search.details.groups.map(group => [group.id, group.hits.length]), [['historian', 1], ['archive', 3]]);
  assert.ok(ARCHIVED_NOTES >= 3);
  let compared = 0;
  for (const group of search.details.groups) {
    const source = SOURCES.find(each => each.id === group.id);
    for (const [index, hit] of group.hits.entries()) {
      const id = `${group.id}-${index}`;
      // The model calls the read line's tool itself, and gives the same line to recall.
      const [direct, through] = await f.turn([{ id: `direct-${id}`, name: hit.read.tool, arguments: hit.read.args }, { id: `through-${id}`, name: RECALL_TOOL, arguments: { read: hit.read } }]);
      assert.deepEqual([direct.isError, through.isError], [false, false], through.content[0].text);
      assert.ok(direct.content[0].text.length > 100);
      assert.equal(through.content[0].text, `${head(source, hit.read.tool)}${direct.content[0].text}`, id);
      assert.deepEqual(f.seen.filter(call => call.parent === `through-${id}`).map(call => [call.tool, call.input]), [[hit.read.tool, hit.read.args]]);
      compared += 1;
    }
  }
  assert.equal(compared, 4);
  // A hook that refuses nested calls refuses a nested read as it refuses a nested search: the read fails with the hook's reason.
  blocked = true;
  const [hit] = search.details.groups[0].hits;
  const [refusedRead, refusedSearch] = await f.turn([{ id: 'blocked-read', name: RECALL_TOOL, arguments: { read: hit.read } }, { id: 'blocked-search', name: RECALL_TOOL, arguments: { query: 'kestrel gateway', sources: ['historian'] } }]);
  assert.equal(refusedRead.content[0].text, `${notRead(HISTORIAN, HISTORIAN_TOOL)}failed; reads of records are not approved here\n`);
  assert.deepEqual(refusedSearch.details.silent.map(source => [source.status, source.reason]), [['failed', 'reads of records are not approved here']]);
  assert.deepEqual(['blocked-read', 'blocked-search'].map(id => f.seen.filter(call => call.parent === id).map(call => call.tool)), [[HISTORIAN_TOOL], [HISTORIAN_TOOL]]);
  // A blank query beside a valid read is both: refused with the reason that names both, and nothing is called.
  blocked = false;
  const seenBefore = f.seen.length;
  const both = await recalled(f, 'both', { query: ' \n', read: hit.read });
  assert.deepEqual([both.isError, both.content[0].text.includes('recall takes either query, to search, or read, to read a hit: this call has both')], [true, true], both.content[0].text);
  assert.deepEqual(f.seen.slice(seenBefore).map(call => [call.tool, call.parent]), [[RECALL_TOOL, undefined]], 'no nested call');
  // A read with a null beside it, as a model that fills every field sends it, is that read.
  const filled = await recalled(f, 'filled', { query: null, read: hit.read, sources: null, scope: null, after: null, before: null, mode: null, limit: null });
  assert.ok(filled.content[0].text.startsWith(head(HISTORIAN, HISTORIAN_TOOL)), filled.content[0].text);
  assert.deepEqual(f.errors, []);
});

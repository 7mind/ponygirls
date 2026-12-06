// The four remote sources: what each makes of a query, that no text of a caller reaches the mode, the scope or a
// filter, the answers their real tools gave (recorded by tests/real/ on controlled content), and what an answer of
// another form comes to.
import assert from 'node:assert/strict';
import test from 'node:test';
import { execFileSync } from 'node:child_process';
import { mkdirSync, readFileSync, realpathSync } from 'node:fs';
import { join, resolve } from 'node:path';
import * as sdk from '@earendil-works/pi-coding-agent';
import { answerOf, answerText } from '../src/answer.ts';
import { BLABBER, BLABBER_TOOL } from '../src/blabber.ts';
import { DEFAULT_BOUNDS, REMOTE_SOURCE_BOUND_MS, UNREADABLE_BEGINNING_CHARS, recall } from '../src/call.ts';
import { CHRONICLE, CHRONICLE_SEARCH } from '../src/chronicle.ts';
import { HAYSTACK, HAYSTACK_RETRIEVE } from '../src/haystack.ts';
import { MANURE, MANURE_SEARCH } from '../src/manure.ts';
import { SOURCES } from '../src/sources.ts';
import { RECALL_TOOL } from '../src/tool.ts';
import { sessionProject } from '../index.ts';
import { ANSWER_MAX_CHARS } from '../src/answer.ts';
import { NEVER, Random, finished, manualTimers, plainQuery, realSession, scratch, scriptedHost } from './fixtures.mjs';
import { BLABBER_CASES, CHRONICLE_CASES, HAYSTACK_CASES, MANURE_CASES, verifyBlabber, verifyChronicle, verifyHaystack, verifyManure } from './remote-cases.mjs';

const REMOTE = [HAYSTACK, CHRONICLE, MANURE, BLABBER];
const fixtureOf = service => JSON.parse(readFileSync(join(import.meta.dirname, 'fixtures', `${service}.json`), 'utf8'));
const FIXTURES = { haystack: fixtureOf('haystack'), chronicle: fixtureOf('chronicle'), manure: fixtureOf('manure'), blabber: fixtureOf('blabber') };
/** The recorded outcome of a case of a source's fixture. */
const recorded = (source, name) => structuredClone(FIXTURES[source.id].cases.find(each => each.name === name).outcome);
/** A host that has every tool of these sources and answers the search tools with `answers` (by source id), an unknown text otherwise. */
function hostOf(sources, answers = {}) {
  return scriptedHost(Object.fromEntries(sources.flatMap(source => source.tools.map(tool => [tool, { exposure: 'deferred', active: false, answer: () => answers[source.id] ?? 'no answer scripted' }]))));
}
/** One call of the core for one source; the result of that source and the calls it made. */
async function asked(source, overrides, answers) {
  const host = hostOf([source], answers);
  const [result] = await finished(recall([source], plainQuery({ query: 'kestrel gateway', limit: 4, ...overrides }), host, manualTimers(), DEFAULT_BOUNDS, NEVER));
  return { result, calls: host.calls.map(({ tool, args }) => ({ tool, args })) };
}

for (const [service, cases, verify] of [['haystack', HAYSTACK_CASES, verifyHaystack], ['chronicle', CHRONICLE_CASES, verifyChronicle], ['manure', MANURE_CASES, verifyManure], ['blabber', BLABBER_CASES, verifyBlabber]]) {
  test(`${service}: the answers its real tool gave read as the hits they hold, and each hit's read call returned that hit`, () => {
    const fixture = FIXTURES[service];
    assert.equal(fixture.service, service);
    // Where the answers came from: a server built from a commit of this repository, by the script named.
    assert.match(fixture.recorded.commit, /^[0-9a-f]{40}$/);
    assert.equal(fixture.recorded.dirty, false, 'recorded from a committed tree');
    assert.equal(fixture.recorded.by, `tests/real/${service}.mjs`);
    assert.match(fixture.recorded.server, new RegExp(`/libexec/${service}-server$`));
    assert.equal(fixture.cases.length, cases.length);
    verify(fixture.cases);
    // Every case that reached the tool was answered by it: an error only where the case is one of a refusal.
    for (const each of fixture.cases) assert.equal(each.outcome.isError, each.name.startsWith('a refused '), each.name);
  });
}

const MODES = [null, 'lexical', 'semantic', 'hybrid', 'literal'];
const DATES = [[null, null], ['2026-12-01', null], [null, '2026-12-06T10:00:00+01:00'], ['2026-11-25T12:00:00Z', '2026-12-06']];
/** What each source makes of a query: the arguments of its one call, or why it is not called. */
const EXPECTED = {
  haystack: ({ mode, scope, after, before }) => after !== null || before !== null ? 'it cannot narrow a search by date (after, before)'
    : { tool: HAYSTACK_RETRIEVE, args: { query: 'kestrel gateway', ...(mode === null ? {} : { mode }), ...(scope === 'project' ? { project: 'recall-fixture' } : {}), limit: 4 } },
  chronicle: ({ mode, scope, after, before }) => ({ tool: CHRONICLE_SEARCH, args: { query: 'kestrel gateway', mode: mode === null ? 'lexical' : mode,
    ...(scope === 'project' ? { project: '/fixture/worktrees/recall-fixture-1' } : {}),
    ...(after === null ? {} : { after: after === '2026-12-01' ? '2026-12-01T00:00:00.000Z' : '2026-11-25T12:00:00.000Z' }),
    ...(before === null ? {} : { before: before === '2026-12-06' ? '2026-12-05T23:59:59.999Z' : '2026-12-06T08:59:59.999Z' }), limit: 4 } }),
  manure: ({ mode, scope, after, before }) => after !== null || before !== null ? 'it cannot narrow a search by date (after, before)'
    : { tool: MANURE_SEARCH, args: { query: `${mode === null ? '' : `mode:${mode} `}${scope === 'project' ? 'project:"/fixture/checkouts/recall-fixture" ' : ''}text:"kestrel gateway"`, limit: 4 } },
  blabber: ({ mode, after, before }) => after !== null || before !== null ? 'it cannot narrow a search by date (after, before)'
    : { tool: BLABBER_TOOL, args: { action: 'search', query: 'kestrel gateway', ...(mode === null ? {} : { mode }), limit: 4 } },
};

test('a query becomes exactly the call of each source for every mode, scope and date; what a source cannot apply leaves it uncalled, with the reason', async () => {
  for (const source of REMOTE) {
    for (const mode of MODES) for (const scope of ['project', 'all']) for (const [after, before] of DATES) {
      const what = `${source.id}: ${JSON.stringify({ mode, scope, after, before })}`;
      const { result, calls } = await asked(source, { mode, scope, after, before });
      const expected = mode === 'literal' ? `it cannot search in mode literal; it has lexical, semantic, hybrid` : EXPECTED[source.id]({ mode, scope, after, before });
      if (typeof expected === 'string') {
        assert.deepEqual([result.status, result.reason, calls], ['not-applicable', expected, []], what);
        continue;
      }
      assert.deepEqual(calls, [expected], what);
      assert.equal(result.modeChosen, mode !== null, what);
    }
  }
});

test('the session of a directory whose repository cannot be resolved: the sources that name a project by it are not called under the scope project', async () => {
  const project = { directory: '/gone', repository: { kind: 'unknown', reason: 'ENOENT: no such directory' } };
  for (const source of [HAYSTACK, MANURE]) {
    const { result, calls } = await asked(source, { project });
    assert.deepEqual([result.status, calls], ['not-applicable', []], source.id);
    assert.match(result.reason, /^the project of this session could not be (named|resolved) \(ENOENT: no such directory\); scope all asks every project$/);
    assert.equal((await asked(source, { project, scope: 'all' })).calls.length, 1, `${source.id}: scope all needs no project`);
  }
  // Chronicle's project is the working directory itself.
  assert.deepEqual((await asked(CHRONICLE, { project })).calls[0].args.project, '/gone');
});

test('each of the four is a remote source: it has the remote bound, and not the local one', async () => {
  for (const source of REMOTE) {
    assert.equal(source.place, 'remote', source.id);
    const timers = manualTimers();
    const host = scriptedHost(Object.fromEntries(source.tools.map(tool => [tool, { exposure: 'deferred', active: false, answer: () => new Promise(() => {}) }])));
    let results = null;
    recall([source], plainQuery({ scope: 'all' }), host, timers, DEFAULT_BOUNDS, NEVER).then(value => { results = value; });
    await timers.advance(REMOTE_SOURCE_BOUND_MS - 1);
    assert.equal(results, null, `${source.id} is still out one millisecond before the remote bound`);
    await timers.advance(1);
    assert.deepEqual([results[0].status, results[0].reason], ['timed-out', `no answer within its ${REMOTE_SOURCE_BOUND_MS} ms`], source.id);
  }
});

/** Pieces that mean something in one of the four dialects, and plain words. */
const PIECES = ['"', '-', ':', '(', ')', ' OR ', ' or ', ' AND ', 'NOT ', 'mode:semantic', 'mode:catalogue', 'MODE:hybrid', 'project:/other', 'project:"/other"', 'tag:secret', 'access:public', 'state:ready',
  'sort:name', 'text:"x"', 'room:elsewhere', 'sender:alice', 'after:2020-01-01', 'gitBranch:main', '\\', '\\"', '\n', '\t', "'", '*', '|', '&', '!', '<->', 'kestrel', 'gateway', ' ', '  ', '😀', '\u2028', '\u00a0', '"open', 'é'];
function generatedText(random) {
  let text = '';
  for (let piece = 0, pieces = 1 + random.below(8); piece < pieces; piece++) text += random.pick(PIECES);
  return text.trim() === '' ? `kestrel${text}` : text;
}
/** What the real parser of Manure's expressions makes of these expressions: this repository's `manure.query`, in Python. */
function manurePlans(expressions) {
  const source = process.env.RECALL_MANURE_SOURCE ?? resolve(import.meta.dirname, '../../../../../manure');
  const program = 'import json,sys\nfrom manure.query import parse_expression, QueryError\nout=[]\nfor e in json.load(sys.stdin):\n' +
    '    try:\n        p=parse_expression(e); out.append({**p.as_dict(), "modeExplicit": p.mode_explicit})\n    except QueryError as error:\n        out.append({"error": error.message})\nprint(json.dumps(out))\n';
  return JSON.parse(execFileSync('python3', ['-c', program], { input: JSON.stringify(expressions), encoding: 'utf8', env: { ...process.env, PYTHONPATH: source }, timeout: 60_000, maxBuffer: 64 * 1024 * 1024 }));
}

test("no text of a caller's query changes the mode, the scope or a filter: over generated queries of the dialects' own characters", async () => {
  const random = new Random(20261206);
  const expressions = [];
  for (let round = 0; round < 400; round++) {
    const text = generatedText(random);
    const chosen = { mode: random.pick([null, 'lexical', 'semantic', 'hybrid']), scope: random.pick(['project', 'all']) };
    for (const source of REMOTE) {
      const what = `${source.id}: ${JSON.stringify(text)} ${JSON.stringify(chosen)}`;
      const dates = source === CHRONICLE && random.below(2) === 0 ? { after: '2026-12-01', before: '2026-12-06' } : { after: null, before: null };
      const { calls: [call] } = await asked(source, { ...chosen, ...dates, query: text });
      const { calls: [plain] } = await asked(source, { ...chosen, ...dates, query: 'kestrel' });
      assert.ok(call !== undefined && plain !== undefined, what);
      // Every argument but the one that carries the text is what it is for a plain word.
      assert.deepEqual({ ...call.args, query: null }, { ...plain.args, query: null }, what);
      assert.equal(call.tool, plain.tool, what);
      if (source !== MANURE) { assert.equal(call.args.query, text, `${what}: the text is passed as it is`); continue; }
      expressions.push({ expression: call.args.query, text, chosen });
    }
  }
  // Manure's query is an expression: its own parser reads the caller's text as text, whole, and nothing else from it.
  const plans = manurePlans(expressions.map(each => each.expression));
  assert.equal(plans.length, 400);
  plans.forEach((plan, index) => {
    const { expression, text, chosen } = expressions[index];
    assert.deepEqual(plan, { q: text, mode: chosen.mode === null ? 'hybrid' : chosen.mode, modeExplicit: chosen.mode !== null, projectPath: chosen.scope === 'project' ? '/fixture/checkouts/recall-fixture' : null,
      visibility: null, itemState: null, includeExpired: false, kind: null, createdByUser: null, sort: 'created_at', direction: 'desc', tags: [], hostname: null }, expression);
  });
});

test('a project path of any characters is one term of the Manure expression', () => {
  const roots = ['/work/my project', '/work/a"b', '/work/mode:semantic text:"x"', '/work/it\'s\\here', '/work/é😀'];
  const expressions = roots.map(root => MANURE.plan({ query: 'kestrel', mode: 'lexical', scope: 'project', project: { directory: root, repository: { kind: 'named', name: 'x', root } }, after: null, before: null, limit: 3 }).call.args.query);
  manurePlans(expressions).forEach((plan, index) => assert.deepEqual([plan.projectPath, plan.q, plan.mode, plan.tags], [roots[index], 'kestrel', 'lexical', []], expressions[index]));
});

/** For each source: a recorded answer with hits, and the same answer in forms the adapter does not know. */
const GOOD = { haystack: 'lexical, the project', chronicle: 'lexical, the project', manure: 'lexical, the project', blabber: 'lexical' };
/** A change of an outcome's structured content. */
const withStructured = change => outcome => { change(outcome.structured); return outcome; };
const unstructured = outcome => ({ ...outcome, structured: null });
const UNKNOWN_FORMS = {
  haystack: [
    ['another name for the hits', withStructured(whole => { whole.structuredContent.results = whole.structuredContent.sources; delete whole.structuredContent.sources; })],
    ['a count as a number', withStructured(whole => { whole.structuredContent.total = 1; })],
    ['another mode than the one asked', withStructured(whole => { whole.structuredContent.effective_mode = 'hybrid'; })],
    ['a revision below 1', withStructured(whole => { whole.structuredContent.sources[0].revision = 0; })],
    ['an empty key', withStructured(whole => { whole.structuredContent.sources[0].key = ''; })],
    ['text alone, without the structured answer', withStructured(whole => { delete whole.structuredContent; })],
    ['nothing structured, as after a hook replaced the result', unstructured],
  ],
  chronicle: [
    ['an answer cut in the middle', withStructured(whole => { whole.content[0].text = whole.content[0].text.slice(0, Math.floor(whole.content[0].text.length / 2)); })],
    ['an answer cut as pi cuts a long text', withStructured(whole => { const text = whole.content[0].text; whole.content[0].text = `${text.slice(0, 200)}\n…512 chars truncated…\n${text.slice(-200)}`; })],
    ['another envelope', withStructured(whole => { whole.content[0].text = JSON.stringify({ result: JSON.parse(whole.content[0].text).Search.result }); })],
    ['a hit without a passage', withStructured(whole => { const answer = JSON.parse(whole.content[0].text); answer.Search.result.hits[0].chunks = []; whole.content[0].text = JSON.stringify(answer); })],
    ['a passage without a span to read from', withStructured(whole => { const answer = JSON.parse(whole.content[0].text); answer.Search.result.hits[0].chunks[0].spans = []; whole.content[0].text = JSON.stringify(answer); })],
    ['a session id that is no id', withStructured(whole => { const answer = JSON.parse(whole.content[0].text); answer.Search.result.hits[0].session.id = 'latest'; whole.content[0].text = JSON.stringify(answer); })],
    ['a view without its revision', withStructured(whole => { const answer = JSON.parse(whole.content[0].text); answer.Search.result.hits[0].session.view = { generationId: null }; whole.content[0].text = JSON.stringify(answer); })],
    ['the readable report instead of JSON', withStructured(whole => { whole.content[0].text = 'Search: 2 sessions\n1. Kestrel gateway rollout'; })],
    ['nothing structured', unstructured],
  ],
  manure: [
    ['a page of the catalogue', withStructured(whole => { whole.structuredContent = { artifacts: whole.structuredContent.hits.map(hit => hit.artifact), next_cursor: null, mode: 'catalogue', notice: null, pending_note: null }; })],
    ['another mode than the one asked', withStructured(whole => { whole.structuredContent.mode = 'semantic'; })],
    ['an artifact id of another form', withStructured(whole => { whole.structuredContent.hits[0].artifact.artifact_id = 'artifact-1'; })],
    ['a total as a string', withStructured(whole => { whole.structuredContent.total = '1'; })],
    ['text alone, without the structured answer', withStructured(whole => { delete whole.structuredContent; })],
    ['nothing structured', unstructured],
  ],
  blabber: (() => {
    const header = lines => lines.findIndex(line => / rank 1 · /.test(line));
    const text = change => outcome => ({ ...outcome, text: change(outcome.text.split('\n')).join('\n') });
    return [
      ['a text cut in the middle', outcome => ({ ...outcome, text: outcome.text.slice(0, outcome.text.indexOf(' rank 2 · ') + 20) })],
      ['a text cut as a hook would cut it', text(all => [...all.slice(0, header(all) + 1), '…512 chars truncated…', ...all.slice(-1)])],
      ['fewer hits than the first line counts', text(all => all.filter((_line, index) => index !== header(all) && index !== header(all) + 1))],
      ['another header', text(all => all.map(line => line.replace(' rank 1 · room ', ' rank 1 · channel ')))],
      ['a message number that is none', text(all => all.map(line => / rank 1 · /.test(line) ? line.replace(/ · #\d+ /, ' · #? ') : line))],
      ['another first line', text(all => [all[0].replace('search results you asked for with the blabber tool', 'results'), ...all.slice(1)])],
      ['another mode than the one asked', text(all => [all[0].replace(', lexical search in ', ', hybrid search in '), ...all.slice(1)])],
      ['the text that withholds a stale search', outcome => ({ ...outcome, text: '[blabber abcdef] This search result is withheld: the membership of the room changed.' })],
      ['a line of a message before any hit', text(all => [all[0], all[header(all) + 1], ...all.slice(1)])],
    ];
  })(),
};

test("an answer of an unknown form, a cut answer and an error result are that source's status, and the other sources' hits are kept", async () => {
  const good = Object.fromEntries(REMOTE.map(source => [source.id, recorded(source, GOOD[source.id])]));
  const run = async answers => {
    const host = hostOf(REMOTE, answers);
    const results = await finished(recall(REMOTE, plainQuery({ query: 'kestrel gateway', mode: 'lexical', scope: 'all' }), host, manualTimers(), DEFAULT_BOUNDS, NEVER));
    return Object.fromEntries(results.map(result => [result.id, result]));
  };
  const whole = await run(good);
  for (const source of REMOTE) assert.equal(whole[source.id].status, 'answered', `${source.id}: its recorded answer is read`);
  for (const source of REMOTE) {
    const variants = [...UNKNOWN_FORMS[source.id].map(([name, change]) => [name, change(recorded(source, GOOD[source.id])), 'unreadable']),
      ['an error result', recorded(source, 'a refused query'), 'error'], ['an error of pi, as for a server that is not connected', { text: `MCP server "${source.id}" is still starting.`, isError: true, structured: null }, 'error']];
    for (const [name, outcome, kind] of variants) {
      const what = `${source.id}: ${name}`;
      const results = await run({ ...good, [source.id]: outcome });
      assert.equal(results[source.id].status, 'failed', what);
      if (kind === 'unreadable') {
        assert.ok(results[source.id].reason.startsWith('its answer could not be read; it begins: '), `${what}: ${results[source.id].reason}`);
        assert.ok(results[source.id].reason.length <= 'its answer could not be read; it begins: '.length + UNREADABLE_BEGINNING_CHARS, what);
      } else assert.ok(results[source.id].reason.length > 0 && !results[source.id].reason.startsWith('its answer could not be read'), `${what}: ${results[source.id].reason}`);
      for (const other of REMOTE) if (other !== source) assert.deepEqual(results[other.id], whole[other.id], `${what}: the hits of ${other.id} are kept`);
    }
  }
  assert.equal((await run({ ...good, haystack: { text: 'MCP server "haystack" is still starting.', isError: true, structured: null } })).haystack.reason, 'MCP server "haystack" is still starting.', 'the reason pi gives');
});

test('the recorded answers as recall shows them: each source under its heading, a message of another room without a read line, the whole within its bound', async () => {
  const host = hostOf(REMOTE, Object.fromEntries(REMOTE.map(source => [source.id, recorded(source, GOOD[source.id])])));
  const results = await finished(recall(REMOTE, plainQuery({ query: 'kestrel gateway', mode: 'lexical', scope: 'project', limit: 10 }), host, manualTimers(), DEFAULT_BOUNDS, NEVER));
  const answer = answerOf(results, ANSWER_MAX_CHARS);
  const text = answerText(answer);
  assert.ok(text.length <= ANSWER_MAX_CHARS);
  assert.deepEqual(answer.groups.map(group => [group.id, group.mode, group.modeChosen, group.leftOut]), [['haystack', 'lexical', true, 0], ['chronicle', 'lexical', true, 0], ['manure', 'lexical', true, 0], ['blabber', 'lexical', true, 0]]);
  const headings = text.split('\n').filter(line => line.startsWith('## '));
  assert.deepEqual(headings, [
    '## Haystack (haystack): 1 of 1 hits, mode lexical, searched titles, descriptions and tags of the records of project recall-fixture, archived ones left out',
    '## Chronicle (chronicle): 2 of 2 hits, mode lexical, searched the indexed sessions whose project is /fixture/worktrees/recall-fixture-1',
    '## Manure (manure): 1 of 1 hits, mode lexical, searched the metadata of the artifacts uploaded with the project path /fixture/checkouts/recall-fixture',
    '## Blabber (blabber): 3 of 3 hits, mode lexical, searched the messages of every room of which the account of this session is a member, archived rooms left out',
  ]);
  const elsewhere = text.split('\n').findIndex(line => /^\d\. message #1 of room recall-elsewhere, which only a session attached to that room can read whole: /.test(line));
  assert.ok(elsewhere >= 0, text);
  assert.equal(text.split('\n')[elsewhere + 1], '   The dashboards take the palette of the kestrel gateway.');
  assert.match(text.split('\n')[elsewhere + 2], /^2\. message #1 of room recall-fixture \(this session's room\): /, 'no read line under a hit that this session cannot read');
  assert.ok(text.includes('   read: blabber {"action":"read","before":2,"limit":1}\n'));
  assert.ok(text.includes('   read: mcp__haystack__get {"key":"recall-fixture:decision-kestrel-gateway"}\n'));
  assert.ok(/   read: mcp__manure__get_artifact \{"artifact_id":"[0-9a-f]{32}"\}\n/.test(text));
  assert.ok(/   read: mcp__chronicle__read_message_context \{"sessionId":"[0-9a-f-]{36}","view":\{"revision":1,"generationId":"[0-9a-f-]{36}"\},"anchor":\{"messageId":"[a-z0-9-]+","start":\d+,"end":\d+\},"beforeBytes":2048,"afterBytes":2048\}\n/.test(text));
  // The text that pi cuts above 20 KB is not what an MCP adapter reads: the structured answer is whole.
  for (const source of [HAYSTACK, CHRONICLE, MANURE]) {
    const cut = { ...recorded(source, GOOD[source.id]), text: 'mode: lex\n…20000 chars truncated…\n}' };
    assert.equal((await asked(source, { mode: 'lexical' }, { [source.id]: cut })).result.status, 'answered', `${source.id}: read from the structured content`);
  }
  // A source's own default is named by the mode it says it answered in.
  const own = await asked(HAYSTACK, { mode: null }, { haystack: recorded(HAYSTACK, 'its own default, the project') });
  assert.deepEqual([own.result.status, own.result.mode, own.result.modeChosen], ['answered', 'hybrid', false]);
});

test('the list of sources is in the order of the groups: Haystack first, Chronicle after the Historian, the archive, then Manure and Blabber', () => {
  assert.deepEqual(SOURCES.map(source => source.id), ['haystack', 'historian', 'chronicle', 'archive', 'manure', 'blabber']);
  for (const source of REMOTE) assert.deepEqual([source.abilities.modes.literal, source.abilities.modes.lexical, source.abilities.modes.semantic, source.abilities.modes.hybrid], [null, 'lexical', 'semantic', 'hybrid'], source.id);
});

test('real Pi: a session without their servers has the four remote sources not installed; with the Blabber extension and no room it is unavailable; nothing is called', { timeout: 60000 }, async t => {
  // pi's own MCP support with no server configured, and the Blabber extension without settings or a room.
  const f = await realSession(t, { extensions: ['ponygirls-recall', 'ponygirls-blabber'], beside: [sdk.createMcpExtension()] });
  const [message] = await f.turn([{ id: 'remote', name: RECALL_TOOL, arguments: { query: 'kestrel gateway', sources: REMOTE.map(source => source.id) } }]);
  assert.equal(message.isError, false, message.content[0].text);
  assert.deepEqual(message.details.groups, []);
  assert.deepEqual(message.details.silent.map(source => [source.id, source.status, source.reason]), [
    ['haystack', 'not-installed', 'its tool mcp__haystack__retrieve is not registered in this session'],
    ['chronicle', 'not-installed', 'its tool mcp__chronicle__search_sessions is not registered in this session'],
    ['manure', 'not-installed', 'its tool mcp__manure__search is not registered in this session'],
    ['blabber', 'unavailable', 'its tool blabber is withdrawn: the Blabber extension offers it while this session is attached to a room (/blabber enable <room>)'],
  ]);
  assert.deepEqual(f.seen.filter(call => call.parent !== undefined), [], 'no nested call');
  assert.deepEqual(f.errors, []);
  // Without the extension Blabber is not installed either.
  const bare = await realSession(t, { extensions: ['ponygirls-recall'] });
  const [none] = await bare.turn([{ id: 'none', name: RECALL_TOOL, arguments: { query: 'kestrel gateway', sources: ['blabber'] } }]);
  assert.deepEqual(none.details.silent.map(source => [source.id, source.status]), [['blabber', 'not-installed']]);
});

test("the project of a session: the repository's name and its main checkout from any worktree, the directory itself outside a repository, unknown where it is gone", t => {
  const directory = realpathSync(scratch(t, 'project'));
  const main = join(directory, 'kestrel'), worktree = join(directory, 'kestrel-worktree'), plain = join(directory, 'plain');
  mkdirSync(join(main, 'nested'), { recursive: true }); mkdirSync(plain);
  const git = (...args) => execFileSync('git', ['-C', main, '-c', 'user.name=fixture', '-c', 'user.email=fixture@example.invalid', ...args], { stdio: 'ignore' });
  git('init', '--quiet'); git('commit', '--quiet', '--allow-empty', '-m', 'first'); git('worktree', 'add', '--quiet', worktree);
  const named = { kind: 'named', name: 'kestrel', root: main };
  assert.deepEqual(sessionProject(main), { directory: main, repository: named });
  assert.deepEqual(sessionProject(join(main, 'nested')), { directory: join(main, 'nested'), repository: named }, 'a subdirectory');
  assert.deepEqual(sessionProject(worktree), { directory: worktree, repository: named }, 'a linked worktree is the same project, and its root is the main checkout');
  assert.deepEqual(sessionProject(plain), { directory: plain, repository: { kind: 'named', name: 'plain', root: plain } });
  const gone = sessionProject(join(directory, 'gone'));
  assert.deepEqual([gone.directory, gone.repository.kind], [join(directory, 'gone'), 'unknown']);
  assert.ok(gone.repository.reason.length > 0);
});

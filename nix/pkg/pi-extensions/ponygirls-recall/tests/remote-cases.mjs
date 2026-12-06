// The cases of the remote sources and what each must come to: used by the recording scripts of tests/real/, which
// put these queries to the real servers and fail when an answer no longer reads as expected, and by the check, which
// reads the recorded answers.
import assert from 'node:assert/strict';
import { BLABBER, BLABBER_LONGEST_QUERY, BLABBER_TOOL } from '../src/blabber.ts';
import { CHRONICLE, CHRONICLE_CONTEXT_BYTES, CHRONICLE_LONGEST_PROJECT, CHRONICLE_LONGEST_QUERY, CHRONICLE_READ, CHRONICLE_SEARCH } from '../src/chronicle.ts';
import { HAYSTACK, HAYSTACK_GET, HAYSTACK_LONGEST_QUERY, HAYSTACK_RETRIEVE } from '../src/haystack.ts';
import { MANURE, MANURE_GET, MANURE_LONGEST_TEXT, MANURE_SEARCH } from '../src/manure.ts';
import { mcpAnswer } from '../src/mcp.ts';

/** The project of the session that the cases ask from: a worktree of a repository whose main checkout is elsewhere. */
export const FIXTURE_PROJECT = { directory: '/fixture/worktrees/recall-fixture-1', repository: { kind: 'named', name: 'recall-fixture', root: '/fixture/checkouts/recall-fixture' } };
const query = (text, mode, overrides = {}) => ({ query: text, mode, scope: 'project', project: FIXTURE_PROJECT, after: null, before: null, limit: 10, ...overrides });
const byName = (cases, name) => { const found = cases.find(each => each.name === name); assert.ok(found !== undefined, `the case "${name}" is recorded`); return found; };
/** A text of exactly `units` UTF-16 units made of one word again and again, which every dialect takes for that word. */
const wordsOf = units => 'kestrel '.repeat(Math.ceil(units / 8)).slice(0, units);

/**
 * What every recorded case must hold, whatever the source. A case is the call its adapter plans for a query, or, with
 * `direct`, a call that the adapter does not make, put to the tool to record how it refuses. The outcome reads as
 * hits unless the case is one of a refusal, and every hit's read call was made and answered without an error.
 * `registered` are the source's tools as the recording session had them, for a source whose plan reads them.
 * Returns the readings by case name.
 */
function readCases(source, cases, expected, registered) {
  assert.deepEqual(cases.map(each => each.name), expected.map(each => each.name), 'the recorded cases are the cases of today');
  const readings = new Map();
  for (const { name, query: asked, direct } of expected) {
    const recorded = byName(cases, name);
    assert.deepEqual(recorded.query, asked, name);
    if (direct === undefined) {
      const plan = source.plan(asked, registered);
      assert.equal(plan.kind, 'call', `${name}: ${JSON.stringify(plan)}`);
      assert.deepEqual(recorded.call, plan.call, `${name}: the recorded call is the call the adapter plans`);
    } else assert.deepEqual(recorded.call, direct, `${name}: the recorded call is the one put to the tool directly`);
    const reading = source.read(recorded.outcome, asked);
    readings.set(name, reading);
    if (reading.kind !== 'hits') { assert.deepEqual(recorded.reads, [], name); continue; }
    assert.equal(recorded.reads.length, reading.hits.length, `${name}: one read a hit`);
    reading.hits.forEach((hit, index) => {
      // A hit without a read call has none recorded.
      if (hit.read === null) { assert.equal(recorded.reads[index], null, `${name}: hit ${index + 1} has no read call`); return; }
      assert.deepEqual(recorded.reads[index].call, hit.read, `${name}: the read call of hit ${index + 1}`);
      assert.equal(recorded.reads[index].outcome.isError, false, `${name}: the read of hit ${index + 1} was answered: ${recorded.reads[index].outcome.text}`);
    });
  }
  return readings;
}
const hitsOf = (readings, name) => { const reading = readings.get(name); assert.equal(reading.kind, 'hits', `${name}: ${JSON.stringify(reading)}`); return reading; };

// Haystack. Five records. Of the project recall-fixture: one with the phrase "kestrel gateway", one with the phrase
// and the word queue, one with the two words apart, one without them. Of another project: one with the phrase.
const KESTREL = 'recall-fixture:decision-kestrel-gateway', QUEUE = 'recall-fixture:pitfall-kestrel-queue', POOL = 'recall-fixture:fact-gateway-pool', FOREIGN = 'other-project:decision-kestrel-colours';
export const HAYSTACK_CASES = [
  { name: 'its own default, the project', query: query('kestrel gateway', 'default') },
  { name: 'lexical, the project', query: query('kestrel gateway', 'lexical') },
  { name: 'semantic, the project', query: query('rebooting the kestrel proxy', 'semantic') },
  { name: 'hybrid, the project', query: query('kestrel gateway', 'hybrid') },
  { name: 'lexical, every project', query: query('kestrel gateway', 'lexical', { scope: 'all' }) },
  { name: 'lexical, no hit', query: query('zeppelin', 'lexical') },
  { name: 'lexical, a quoted phrase', query: query('"kestrel gateway"', 'lexical') },
  { name: 'lexical, a quoted phrase and a minus', query: query('"kestrel gateway" -queue', 'lexical') },
  { name: 'lexical, a colon', query: query('project:other-project mode:semantic kestrel', 'lexical') },
  { name: 'lexical, the longest query', query: query(wordsOf(HAYSTACK_LONGEST_QUERY), 'lexical') },
  // The server has no refusal of its own for a longer query: it answers with its error for what it did not expect.
  { name: 'an error: a query beyond the longest', query: query(wordsOf(HAYSTACK_LONGEST_QUERY + 1), 'lexical') },
  { name: 'an error: a NUL character', query: query('kestrel\u0000gateway', 'lexical') },
];
const keysOf = reading => reading.hits.map(hit => hit.read.args.key);
export function verifyHaystack(cases) {
  const readings = readCases(HAYSTACK, cases, HAYSTACK_CASES, []);
  const plan = name => byName(cases, name).call;
  assert.deepEqual(plan('its own default, the project'), { tool: HAYSTACK_RETRIEVE, args: { query: 'kestrel gateway', project: 'recall-fixture', limit: 10 } }, 'no mode: the tool takes its own default');
  assert.deepEqual(plan('semantic, the project').args, { query: 'rebooting the kestrel proxy', mode: 'semantic', project: 'recall-fixture', limit: 10 });
  assert.deepEqual(plan('lexical, every project').args, { query: 'kestrel gateway', mode: 'lexical', limit: 10 }, 'scope all: no project is given');

  assert.equal(hitsOf(readings, 'its own default, the project').mode, 'hybrid', 'the mode the server says it answered in: its default where it has an embedding service');
  const lexical = hitsOf(readings, 'lexical, the project');
  assert.deepEqual([lexical.mode, lexical.total, lexical.partial], ['lexical', 3, null], 'a lexical answer counts its matches');
  assert.deepEqual(keysOf(lexical).sort(), [KESTREL, POOL, QUEUE].sort(), 'the three records that hold both words');
  const first = lexical.hits.find(hit => hit.read.args.key === KESTREL);
  assert.equal(first.what, `record ${KESTREL} (revision 1): its description`);
  assert.equal(first.excerpt, 'Decided after the rollout of build 1003: a kestrel gateway is restarted node by node, never the whole pool.');
  assert.deepEqual(first.read, { tool: HAYSTACK_GET, args: { key: KESTREL } });
  for (const name of ['semantic, the project', 'hybrid, the project']) {
    const ranked = hitsOf(readings, name);
    assert.deepEqual([ranked.mode, ranked.total, ranked.partial], [name.split(',')[0], null, null], `${name}: a ranking counts candidates, not matches`);
    assert.ok(ranked.hits.length >= 1 && keysOf(ranked).every(key => key.startsWith('recall-fixture:')), `${name}: ${keysOf(ranked).join(', ')}`);
  }
  assert.deepEqual(keysOf(hitsOf(readings, 'lexical, every project')).sort(), [FOREIGN, KESTREL, POOL, QUEUE].sort(), 'scope all reaches the other project');
  assert.deepEqual(hitsOf(readings, 'lexical, no hit'), { kind: 'hits', hits: [], total: 0, partial: null, mode: 'lexical' });
  // The dialect of the lexical mode: a quoted phrase leaves out the record that has the words apart, and a leading
  // minus the record that has the phrase and the word.
  assert.deepEqual(keysOf(hitsOf(readings, 'lexical, a quoted phrase')).sort(), [KESTREL, QUEUE].sort());
  assert.deepEqual(keysOf(hitsOf(readings, 'lexical, a quoted phrase and a minus')), [KESTREL]);
  // A colon is no operator: `project:` and `mode:` in the text are words to find, and no record holds them.
  assert.deepEqual([hitsOf(readings, 'lexical, a colon').hits, hitsOf(readings, 'lexical, a colon').mode], [[], 'lexical']);
  assert.ok(hitsOf(readings, 'lexical, the longest query').hits.length >= 1, 'a query of the longest length is searched');
  assert.deepEqual(readings.get('an error: a query beyond the longest'), { kind: 'failed', reason: 'error unavailable: unavailable' });
  // A NUL in the query does not reach the search: the server refuses the request that carries it.
  assert.deepEqual(readings.get('an error: a NUL character'), { kind: 'failed', reason: 'MCP HTTP request failed with status 400: {"jsonrpc":"2.0","id":null,"error":{"code":-32000,"message":"bad-envelope"}}' });
  // Each read call returned the record of its hit.
  for (const recorded of cases) {
    for (const read of recorded.reads) assert.equal(mcpAnswer(read.outcome).structured.key, read.call.args.key, `${recorded.name}: get returned ${read.call.args.key}`);
  }
}

// Manure. Five artifacts. Uploaded with the project path of recall-fixture's main checkout: one named with the phrase
// "Kestrel gateway", one with the two words apart, two without both. With another project path: one with the phrase
// and the word palette.
const ROOT = FIXTURE_PROJECT.repository.root;
const REPORT = 'Kestrel gateway rollout report', NOTES = 'Gateway notes for the kestrel pool', MOCKUP = 'Kestrel gateway palette mockup';
const manureExpression = text => `mode:lexical text:${JSON.stringify(text)}`;
export const MANURE_CASES = [
  { name: 'its own default, the project', query: query('kestrel gateway', 'default') },
  { name: 'lexical, the project', query: query('kestrel gateway', 'lexical') },
  { name: 'semantic, the project', query: query('the kestrel gateway', 'semantic') },
  { name: 'hybrid, the project', query: query('kestrel gateway', 'hybrid') },
  { name: 'lexical, every project', query: query('kestrel gateway', 'lexical', { scope: 'all' }) },
  { name: 'lexical, no hit', query: query('zeppelin', 'lexical') },
  { name: 'lexical, a quoted phrase', query: query('"kestrel gateway"', 'lexical', { scope: 'all' }) },
  { name: 'lexical, a quoted phrase and a minus', query: query('"kestrel gateway" -palette', 'lexical', { scope: 'all' }) },
  { name: 'lexical, a colon', query: query('project:/fixture/checkouts/other-project mode:semantic tag:mockup kestrel', 'lexical') },
  { name: 'lexical, the longest text', query: query(wordsOf(MANURE_LONGEST_TEXT), 'lexical', { scope: 'all' }) },
  // The tool's parser takes a text of up to 4,096 units; the index behind the server refuses one above 2,048.
  { name: 'a refused text: beyond the longest', query: query(wordsOf(MANURE_LONGEST_TEXT + 1), 'lexical', { scope: 'all' }),
    direct: { tool: MANURE_SEARCH, args: { query: manureExpression(wordsOf(MANURE_LONGEST_TEXT + 1)), limit: 10 } } },
  { name: 'an error: a NUL character', query: query('kestrel\u0000gateway', 'lexical') },
];
const namesOf = reading => reading.hits.map(hit => /^artifact [0-9a-f]{32} "([^"]+)" /.exec(hit.what)[1]);
export function verifyManure(cases) {
  const readings = readCases(MANURE, cases, MANURE_CASES, []);
  const plan = name => byName(cases, name).call;
  assert.deepEqual(plan('its own default, the project'), { tool: MANURE_SEARCH, args: { query: `project:"${ROOT}" text:"kestrel gateway"`, limit: 10 } }, 'no mode term: the tool takes its own default');
  assert.equal(plan('semantic, the project').args.query, `mode:semantic project:"${ROOT}" text:"the kestrel gateway"`);
  assert.equal(plan('lexical, every project').args.query, 'mode:lexical text:"kestrel gateway"', 'scope all: no project term');
  assert.equal(plan('lexical, a colon').args.query, `mode:lexical project:"${ROOT}" text:"project:/fixture/checkouts/other-project mode:semantic tag:mockup kestrel"`);

  assert.equal(hitsOf(readings, 'its own default, the project').mode, 'hybrid', 'the mode the tool says it answered in: its default where the server has an embedding service');
  const lexical = hitsOf(readings, 'lexical, the project');
  assert.deepEqual([lexical.mode, lexical.total, lexical.partial], ['lexical', 2, null], 'a lexical answer counts its matches');
  assert.deepEqual(namesOf(lexical).sort(), [NOTES, REPORT], 'the two artifacts of the project whose names hold both words');
  const first = lexical.hits.find(hit => hit.what.includes(`"${REPORT}"`));
  assert.match(first.what, /^artifact [0-9a-f]{32} "Kestrel gateway rollout report" \(file; tags (report, kestrel|kestrel, report); created \d{4}-\d\d-\d\dT\d\d:\d\d:\d\dZ\)$/);
  assert.equal(first.excerpt, `matched its name: ${REPORT}`);
  assert.deepEqual(first.read, { tool: MANURE_GET, args: { artifact_id: /^artifact ([0-9a-f]{32}) /.exec(first.what)[1] } });
  for (const name of ['semantic, the project', 'hybrid, the project']) {
    const ranked = hitsOf(readings, name);
    assert.deepEqual([ranked.mode, ranked.total, ranked.partial], [name.split(',')[0], null, null], `${name}: a ranking counts candidates, not matches`);
    assert.ok(ranked.hits.length >= 1 && !namesOf(ranked).includes(MOCKUP), name);
  }
  assert.deepEqual(namesOf(hitsOf(readings, 'lexical, every project')).sort(), [NOTES, MOCKUP, REPORT], 'scope all reaches the other project');
  assert.deepEqual(hitsOf(readings, 'lexical, no hit'), { kind: 'hits', hits: [], total: 0, partial: null, mode: 'lexical' });
  // Inside the text the lexical engine keeps its own operators: a quoted phrase leaves out the artifact that has the
  // words apart, and a leading minus the one that has the phrase and the word.
  assert.deepEqual(namesOf(hitsOf(readings, 'lexical, a quoted phrase')).sort(), [MOCKUP, REPORT]);
  assert.deepEqual(namesOf(hitsOf(readings, 'lexical, a quoted phrase and a minus')), [REPORT]);
  // A colon in the caller's text makes no field: the project, the mode and the tags stay what recall asked for, and the words are words to find.
  assert.deepEqual([hitsOf(readings, 'lexical, a colon').hits, hitsOf(readings, 'lexical, a colon').mode], [[], 'lexical']);
  assert.ok(hitsOf(readings, 'lexical, the longest text').hits.length >= 1, 'a text of the longest length is searched');
  // The server has no refusal of its own for either: it answers with its errors for what it did not expect.
  assert.deepEqual(readings.get('a refused text: beyond the longest'), { kind: 'failed', reason: 'search-unavailable: search-unavailable' });
  assert.deepEqual(readings.get('an error: a NUL character'), { kind: 'failed', reason: 'unavailable: unavailable' });
  // Each read call returned the artifact of its hit.
  for (const recorded of cases) {
    for (const read of recorded.reads) assert.equal(JSON.parse(mcpAnswer(read.outcome).text).artifact_id, read.call.args.artifact_id, `${recorded.name}: get_artifact returned ${read.call.args.artifact_id}`);
  }
}

// Chronicle. Six sessions. Of the project of the session that asks: one with the phrase "kestrel gateway", started on
// 20 November; one with the two words apart, started half a millisecond before 1 December; one with the phrase, started
// a tenth of a millisecond into 1 December; one with the phrase and the word harbour, started on 2 December. Of another
// project: one with the phrase, started on 25 November. Of a third: one message of 6,000 bytes of the word zephyrine.
const WORKDIR = FIXTURE_PROJECT.directory;
const ROLLOUT = 'Kestrel gateway rollout', DRAIN = 'Gateway pool drain', AUDIT = 'Kestrel gateway audit', LEDGER = 'Harbour ledger rebuild', DASHBOARDS = 'Kestrel dashboards';
const directoryOf = units => `/fixture/${'d'.repeat(units - '/fixture/'.length)}`;
const longestProject = { ...FIXTURE_PROJECT, directory: directoryOf(CHRONICLE_LONGEST_PROJECT) };
export const CHRONICLE_CASES = [
  { name: 'lexical, the project', query: query('kestrel gateway', 'lexical') },
  { name: 'semantic, the project', query: query('restarting the kestrel gateway', 'semantic') },
  { name: 'hybrid, the project', query: query('kestrel gateway', 'hybrid') },
  { name: 'lexical, every project', query: query('kestrel gateway', 'lexical', { scope: 'all' }) },
  { name: 'lexical, from a date on', query: query('kestrel gateway', 'lexical', { after: '2026-12-01' }) },
  { name: 'lexical, before a date', query: query('kestrel gateway', 'lexical', { before: '2026-12-01' }) },
  { name: 'lexical, from a fraction of a millisecond on', query: query('kestrel gateway', 'lexical', { after: '2026-12-01T00:00:00.000500Z' }) },
  { name: 'lexical, before an instant finer than a microsecond', query: query('kestrel gateway', 'lexical', { before: '2026-11-30T23:59:59.9995004Z' }) },
  { name: 'lexical, from an instant finer than a microsecond on', query: query('kestrel gateway', 'lexical', { after: '2026-11-30T23:59:59.9995004Z' }) },
  { name: 'lexical, between two instants', query: query('kestrel gateway', 'lexical', { scope: 'all', after: '2026-11-25T12:00:00Z', before: '2026-12-02T10:00:00+01:00' }) },
  { name: 'lexical, no hit', query: query('zeppelin', 'lexical') },
  { name: 'lexical, a quoted phrase', query: query('"kestrel gateway"', 'lexical') },
  { name: 'lexical, a quoted phrase and a minus', query: query('"kestrel gateway" -harbour', 'lexical') },
  { name: 'lexical, a colon', query: query('project:/fixture/worktrees/other-project mode:semantic kestrel', 'lexical') },
  { name: 'lexical, the longest project', query: query('kestrel gateway', 'lexical', { project: longestProject }) },
  { name: 'lexical, a message longer than an anchor', query: query('zephyrine', 'lexical', { scope: 'all' }) },
  // pi holds the arguments against the tool's schema before it sends them.
  { name: 'a refused query: beyond the longest', query: query(wordsOf(CHRONICLE_LONGEST_QUERY + 1), 'lexical') },
  // The server itself refuses a project beyond its bound; the adapter plans no such call.
  { name: 'a refused project: beyond the longest', query: query('kestrel gateway', 'lexical', { scope: 'all' }),
    direct: { tool: CHRONICLE_SEARCH, args: { query: 'kestrel gateway', mode: 'lexical', project: directoryOf(CHRONICLE_LONGEST_PROJECT + 1), limit: 10 } } },
  { name: 'lexical, a NUL character', query: query('kestrel\u0000gateway', 'lexical') },
];
const titlesOf = reading => reading.hits.map(hit => /^session [0-9a-f-]{36} "([^"]+)" /.exec(hit.what)[1]).sort();
export function verifyChronicle(cases) {
  const readings = readCases(CHRONICLE, cases, CHRONICLE_CASES, []);
  const plan = name => byName(cases, name).call;
  assert.deepEqual(plan('lexical, the project'), { tool: CHRONICLE_SEARCH, args: { query: 'kestrel gateway', mode: 'lexical', project: WORKDIR, limit: 10 } });
  assert.deepEqual(plan('lexical, every project').args, { query: 'kestrel gateway', mode: 'lexical', limit: 10 }, 'scope all: no project is given');
  // The tool's bounds include their microsecond; recall's `before` does not include its instant.
  assert.deepEqual(plan('lexical, from a date on').args, { query: 'kestrel gateway', mode: 'lexical', project: WORKDIR, after: '2026-12-01T00:00:00.000000Z', limit: 10 });
  assert.deepEqual(plan('lexical, before a date').args, { query: 'kestrel gateway', mode: 'lexical', project: WORKDIR, before: '2026-11-30T23:59:59.999999Z', limit: 10 });
  assert.equal(plan('lexical, from a fraction of a millisecond on').args.after, '2026-12-01T00:00:00.000500Z');
  assert.equal(plan('lexical, before an instant finer than a microsecond').args.before, '2026-11-30T23:59:59.999500Z', 'the last microsecond before the instant');
  assert.equal(plan('lexical, from an instant finer than a microsecond on').args.after, '2026-11-30T23:59:59.999501Z', 'the first microsecond not before the instant');
  assert.deepEqual(plan('lexical, between two instants').args, { query: 'kestrel gateway', mode: 'lexical', after: '2026-11-25T12:00:00.000000Z', before: '2026-12-02T08:59:59.999999Z', limit: 10 });

  const lexical = hitsOf(readings, 'lexical, the project');
  assert.deepEqual([lexical.total, lexical.partial, lexical.mode], [4, null, undefined], 'a lexical answer counts its matches');
  assert.deepEqual(titlesOf(lexical), [DRAIN, LEDGER, AUDIT, ROLLOUT].sort());
  const rollout = lexical.hits.find(hit => hit.what.includes(`"${ROLLOUT}"`));
  assert.match(rollout.what, new RegExp(`^session [0-9a-f-]{36} "Kestrel gateway rollout" \\(started 2026-11-20T10:00:00.000Z; project ${WORKDIR}\\)$`));
  assert.match(rollout.excerpt, /kestrel gateway/);
  assert.deepEqual(Object.keys(rollout.read.args), ['sessionId', 'view', 'anchor', 'beforeBytes', 'afterBytes']);
  assert.deepEqual([rollout.read.tool, rollout.read.args.beforeBytes, rollout.read.args.afterBytes], [CHRONICLE_READ, CHRONICLE_CONTEXT_BYTES, CHRONICLE_CONTEXT_BYTES]);
  assert.ok(rollout.what.includes(rollout.read.args.sessionId));
  for (const name of ['semantic, the project', 'hybrid, the project']) {
    const ranked = hitsOf(readings, name);
    assert.deepEqual([ranked.total, ranked.partial], [null, null], `${name}: a ranking counts candidates, not matches`);
    assert.ok(ranked.hits.length >= 1 && !titlesOf(ranked).includes(DASHBOARDS), name);
  }
  assert.deepEqual(titlesOf(hitsOf(readings, 'lexical, every project')), [DRAIN, LEDGER, DASHBOARDS, AUDIT, ROLLOUT].sort(), 'scope all reaches the other project');
  // The dates are on a session's start, to the microsecond, as the service compares it.
  assert.deepEqual(titlesOf(hitsOf(readings, 'lexical, from a date on')), [LEDGER, AUDIT].sort(), 'the session that started a tenth of a millisecond into the day is of the day');
  assert.deepEqual(titlesOf(hitsOf(readings, 'lexical, before a date')), [DRAIN, ROLLOUT].sort(), 'the session that started half a millisecond before the day is before it');
  assert.deepEqual(titlesOf(hitsOf(readings, 'lexical, from a fraction of a millisecond on')), [LEDGER], 'the session that started 400 microseconds earlier is not from that instant on');
  assert.deepEqual(titlesOf(hitsOf(readings, 'lexical, before an instant finer than a microsecond')), [DRAIN, ROLLOUT].sort(), 'the session that started 400 nanoseconds earlier is before it');
  assert.deepEqual(titlesOf(hitsOf(readings, 'lexical, from an instant finer than a microsecond on')), [LEDGER, AUDIT].sort(), 'and is not from it on');
  assert.deepEqual(titlesOf(hitsOf(readings, 'lexical, between two instants')), [DRAIN, DASHBOARDS, AUDIT].sort(), 'from 25 November 12:00 on, and not the session that started at 09:00 UTC on 2 December, the instant of `before`');
  assert.deepEqual(hitsOf(readings, 'lexical, no hit'), { kind: 'hits', hits: [], total: 0, partial: null });
  // The dialect of the lexical mode: a quoted phrase leaves out the session that has the words apart, and a leading
  // minus the session that has the phrase and the word.
  assert.deepEqual(titlesOf(hitsOf(readings, 'lexical, a quoted phrase')), [LEDGER, AUDIT, ROLLOUT].sort());
  assert.deepEqual(titlesOf(hitsOf(readings, 'lexical, a quoted phrase and a minus')), [AUDIT, ROLLOUT].sort());
  // A colon is no syntax there: `project:` and `mode:` in the text are words to find, and no session holds them.
  assert.deepEqual(hitsOf(readings, 'lexical, a colon').hits, []);
  // A hit in a message of 6,000 bytes has a passage that the tool's read takes as its anchor (readCases: the read was answered).
  assert.deepEqual(titlesOf(hitsOf(readings, 'lexical, a message longer than an anchor')), ['Zephyrine manifest']);
  // A project of the longest length is searched; one unit more the server refuses, and pi a query of one unit more.
  assert.deepEqual(hitsOf(readings, 'lexical, the longest project').hits, []);
  const refused = readings.get('a refused query: beyond the longest');
  assert.equal(refused.kind, 'failed', JSON.stringify(refused));
  assert.match(refused.reason, /^Validation failed for tool "mcp__chronicle__search_sessions": - query: expected at most 2048 characters/);
  assert.deepEqual(readings.get('a refused project: beyond the longest'), { kind: 'failed', reason: 'invalid: invalid text length' });
  // A NUL between two words is answered: the sessions that have the two words side by side.
  assert.deepEqual(titlesOf(hitsOf(readings, 'lexical, a NUL character')), [LEDGER, AUDIT, ROLLOUT].sort());
  // Each read call returned the passage of its hit, from that hit's session.
  for (const recorded of cases) {
    const reading = readings.get(recorded.name);
    recorded.reads.forEach((read, index) => {
      const context = JSON.parse(mcpAnswer(read.outcome).text).MessageContext.result;
      assert.equal(context.sessionId, read.call.args.sessionId, recorded.name);
      assert.ok(context.excerpts.some(excerpt => excerpt.text.includes(reading.hits[index].excerpt) || reading.hits[index].excerpt.includes(excerpt.text)), `${recorded.name}: the context holds the passage of hit ${index + 1}`);
    });
  }
}

// Blabber. Four messages: three in the room of the session that asks (two of another person, one of an earlier
// session of its own account), and one in another room of which the session's account is a member. The session had
// searched before the cases were planned, so its tool listed the modes of its server, which has an embedding service.
export const BLABBER_CASES = [
  { name: 'its own default', query: query('kestrel gateway', 'default') },
  { name: 'lexical', query: query('kestrel gateway', 'lexical') },
  { name: 'semantic', query: query('restarting the kestrel gateway', 'semantic') },
  { name: 'hybrid', query: query('kestrel gateway', 'hybrid') },
  { name: 'lexical, scope all', query: query('kestrel gateway', 'lexical', { scope: 'all', limit: 10 }) },
  { name: 'lexical, no hit', query: query('zeppelin', 'lexical') },
  { name: 'lexical, a quoted phrase and a minus', query: query('"kestrel gateway" -queue', 'lexical', { limit: 10 }) },
  { name: 'lexical, a colon', query: query('room:recall-elsewhere mode:semantic sender:alice kestrel', 'lexical') },
  { name: 'a refused query', query: query('k'.repeat(BLABBER_LONGEST_QUERY + 1), 'lexical') },
];
const messagesOf = reading => reading.hits.map(hit => /^message #(\d+) of room ([a-z0-9-]+) /.exec(hit.what).slice(1, 3).reverse().join(' #'));
/** `registered` is the tool as the recording session had it when the cases were planned. */
export function verifyBlabber(cases, registered) {
  assert.deepEqual(registered.map(tool => [tool.name, tool.parameters.properties.mode.enum]), [[BLABBER_TOOL, ['lexical', 'semantic', 'hybrid']]], 'the tool listed the modes of its server');
  const readings = readCases(BLABBER, cases, BLABBER_CASES, registered);
  const plan = name => byName(cases, name).call;
  assert.deepEqual(plan('its own default'), { tool: BLABBER_TOOL, args: { action: 'search', query: 'kestrel gateway', limit: 10 } }, 'no mode: the tool takes its own default');
  assert.deepEqual(plan('semantic').args, { action: 'search', query: 'restarting the kestrel gateway', mode: 'semantic', limit: 10 });
  assert.deepEqual(plan('lexical, scope all').args, { action: 'search', query: 'kestrel gateway', mode: 'lexical', limit: 10 }, 'the scope changes nothing: the tool knows no project');

  assert.equal(hitsOf(readings, 'its own default').mode, 'hybrid', 'the mode the tool says it answered in: its default where the server has an embedding service');
  const lexical = hitsOf(readings, 'lexical');
  assert.deepEqual([lexical.mode, lexical.total, lexical.partial], ['lexical', 3, null], 'a search by words counts its matches');
  assert.deepEqual(messagesOf(lexical).sort(), ['recall-elsewhere #1', 'recall-fixture #1', 'recall-fixture #3']);
  // A hit names its message and its room, and says why it has no read call: the tool's read takes no room.
  const here = lexical.hits.find(hit => hit.what.startsWith('message #1 of room recall-fixture '));
  assert.match(here.what, /^message #1 of room recall-fixture \(no read line: blabber's read takes no room\): alice\/deploys → room, \d{4}-\d\d-\d\dT\d\d:\d\dZ$/);
  assert.equal(here.excerpt, 'The kestrel gateway restart is done node by node, never the whole pool.');
  const there = lexical.hits.find(hit => hit.what.startsWith('message #1 of room recall-elsewhere '));
  assert.match(there.what, /^message #1 of room recall-elsewhere \(no read line: blabber's read takes no room\): alice\/palette → room, /);
  assert.equal(there.excerpt, 'The dashboards take the palette of the kestrel gateway.');
  for (const name of ['semantic', 'hybrid']) {
    const ranked = hitsOf(readings, name);
    assert.deepEqual([ranked.mode, ranked.total, ranked.partial], [name, null, null], `${name}: a ranking counts candidates, not matches`);
    assert.ok(ranked.hits.length >= 1, name);
  }
  const none = hitsOf(readings, 'lexical, no hit');
  assert.deepEqual([none.hits, none.total, none.partial, none.mode], [[], 0, null, 'lexical']);
  // The dialect of the search by words: a quoted phrase, and a leading minus that leaves a message out.
  assert.deepEqual(messagesOf(hitsOf(readings, 'lexical, a quoted phrase and a minus')).sort(), ['recall-elsewhere #1', 'recall-fixture #1']);
  // A colon is no operator of the tool: `room:`, `mode:` and `sender:` are the web dashboard's, and here words to find.
  assert.deepEqual([hitsOf(readings, 'lexical, a colon').hits, hitsOf(readings, 'lexical, a colon').mode], [[], 'lexical']);
  assert.deepEqual(readings.get('a refused query'), { kind: 'failed', reason: 'blabber search: the query exceeds 2048 characters (UTF-16 units); shorten it' });
  // Every reading of a search that was answered, with hits or without, is under the tool's guard: no hit has a read
  // call, and the reading hands on the result's own details, in which Blabber's extension finds the membership.
  for (const recorded of cases) {
    const reading = readings.get(recorded.name);
    if (reading.kind !== 'hits') { assert.equal(recorded.outcome.isError, true, recorded.name); continue; }
    assert.deepEqual(reading.hits.map(hit => hit.read), reading.hits.map(() => null), recorded.name);
    assert.deepEqual(reading.forwarded, { tool: BLABBER_TOOL, details: recorded.outcome.details }, recorded.name);
    const { action, v, endpoint, owner, room } = recorded.outcome.details;
    assert.deepEqual([action, v, owner, room], ['search', 1, 'pavel', 'recall-fixture'], recorded.name);
    assert.match(endpoint, /^http:\/\/127\.0\.0\.1:\d+$/, recorded.name);
  }
}

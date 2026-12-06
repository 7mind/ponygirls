// The cases of the remote sources and what each must come to: used by the recording scripts of tests/real/, which
// put these queries to the real servers and fail when an answer no longer reads as expected, and by the check, which
// reads the recorded answers.
import assert from 'node:assert/strict';
import { mcpAnswer } from '../src/mcp.ts';
import { BLABBER, BLABBER_LONGEST_QUERY, BLABBER_TOOL } from '../src/blabber.ts';
import { CHRONICLE, CHRONICLE_CONTEXT_BYTES, CHRONICLE_LONGEST_QUERY, CHRONICLE_READ, CHRONICLE_SEARCH } from '../src/chronicle.ts';
import { HAYSTACK, HAYSTACK_GET, HAYSTACK_LONGEST_QUERY, HAYSTACK_RETRIEVE } from '../src/haystack.ts';
import { MANURE, MANURE_GET, MANURE_LONGEST_TEXT, MANURE_SEARCH } from '../src/manure.ts';

/** The project of the session that the cases ask from, and the working directory it has. */
export const FIXTURE_PROJECT = { directory: '/fixture/worktrees/recall-fixture-1', repository: { kind: 'named', name: 'recall-fixture', root: '/fixture/checkouts/recall-fixture' } };
const query = (text, mode, overrides = {}) => ({ query: text, mode, scope: 'project', project: FIXTURE_PROJECT, after: null, before: null, limit: 3, ...overrides });
const byName = (cases, name) => { const found = cases.find(each => each.name === name); assert.ok(found !== undefined, `the case "${name}" is recorded`); return found; };

/**
 * What every recorded case must hold, whatever the source: the call is the one the adapter plans today, the outcome
 * reads as hits unless the case is one of a refusal, and every hit's read call was made and answered without an error.
 * Returns the readings by case name.
 */
function readCases(source, cases, expected) {
  assert.deepEqual(cases.map(each => each.name), expected.map(each => each.name), 'the recorded cases are the cases of today');
  const readings = new Map();
  for (const { name, query: asked } of expected) {
    const recorded = byName(cases, name);
    assert.deepEqual(recorded.query, asked, name);
    const plan = source.plan(asked);
    if (plan.kind !== 'call') { assert.equal(recorded.call, null, name); readings.set(name, plan); continue; }
    assert.deepEqual(recorded.call, plan.call, `${name}: the recorded call is the call the adapter plans`);
    const reading = source.read(recorded.outcome, asked);
    readings.set(name, reading);
    if (reading.kind !== 'hits') { assert.deepEqual(recorded.reads, [], name); continue; }
    assert.equal(recorded.reads.length, reading.hits.length, `${name}: one read a hit`);
    reading.hits.forEach((hit, index) => {
      // A hit that no call of the session can read has no read recorded.
      if (hit.read === null) { assert.equal(recorded.reads[index], null, `${name}: hit ${index + 1} has no read call`); return; }
      assert.deepEqual(recorded.reads[index].call, hit.read, `${name}: the read call of hit ${index + 1}`);
      assert.equal(recorded.reads[index].outcome.isError, false, `${name}: the read of hit ${index + 1} was answered: ${recorded.reads[index].outcome.text}`);
    });
  }
  return readings;
}
const hitsOf = (readings, name) => { const reading = readings.get(name); assert.equal(reading.kind, 'hits', `${name}: ${JSON.stringify(reading)}`); return reading; };

// Haystack. Four records: three of the project recall-fixture, one of another project that shares their words.
const KESTREL = 'recall-fixture:decision-kestrel-gateway', QUEUE = 'recall-fixture:pitfall-kestrel-queue', FOREIGN = 'other-project:decision-kestrel-colours';
export const HAYSTACK_CASES = [
  { name: 'its own default, the project', query: query('kestrel gateway', 'default') },
  { name: 'lexical, the project', query: query('kestrel gateway', 'lexical') },
  { name: 'semantic, the project', query: query('rebooting the kestrel proxy', 'semantic') },
  { name: 'hybrid, the project', query: query('kestrel gateway', 'hybrid') },
  { name: 'lexical, every project', query: query('kestrel gateway', 'lexical', { scope: 'all', limit: 10 }) },
  { name: 'lexical, no hit', query: query('zeppelin', 'lexical') },
  { name: 'lexical, a quoted phrase and a minus', query: query('"kestrel gateway" -queue', 'lexical') },
  { name: 'lexical, a colon', query: query('project:other-project mode:semantic kestrel', 'lexical') },
  { name: 'a refused query', query: query('k'.repeat(HAYSTACK_LONGEST_QUERY + 1), 'lexical') },
];
const keysOf = reading => reading.hits.map(hit => hit.read.args.key);
export function verifyHaystack(cases) {
  const readings = readCases(HAYSTACK, cases, HAYSTACK_CASES);
  const plan = name => byName(cases, name).call;
  assert.deepEqual(plan('its own default, the project'), { tool: HAYSTACK_RETRIEVE, args: { query: 'kestrel gateway', project: 'recall-fixture', limit: 3 } }, 'no mode: the tool takes its own default');
  assert.deepEqual(plan('semantic, the project').args, { query: 'rebooting the kestrel proxy', mode: 'semantic', project: 'recall-fixture', limit: 3 });
  assert.deepEqual(plan('lexical, every project').args, { query: 'kestrel gateway', mode: 'lexical', limit: 10 }, 'scope all: no project is given');

  const own = hitsOf(readings, 'its own default, the project');
  assert.equal(own.mode, 'hybrid', 'the mode the server says it answered in: its default where it has an embedding service');
  const lexical = hitsOf(readings, 'lexical, the project');
  assert.deepEqual([lexical.mode, lexical.total, lexical.partial], ['lexical', lexical.hits.length, null], 'a lexical answer counts its matches');
  assert.ok(lexical.hits.length >= 1 && keysOf(lexical).every(key => key === KESTREL || key === QUEUE), keysOf(lexical).join(', '));
  assert.ok(keysOf(lexical).includes(KESTREL));
  const first = lexical.hits.find(hit => hit.read.args.key === KESTREL);
  assert.match(first.what, new RegExp(`^record ${KESTREL} \\(revision 1\\): its (title|description|tags)$`));
  assert.match(first.excerpt, /kestrel/i);
  assert.deepEqual(first.read, { tool: HAYSTACK_GET, args: { key: KESTREL } });
  for (const name of ['semantic, the project', 'hybrid, the project']) {
    const ranked = hitsOf(readings, name);
    assert.deepEqual([ranked.mode, ranked.total, ranked.partial], [name.split(',')[0], null, null], `${name}: a ranking counts candidates, not matches`);
    assert.ok(ranked.hits.length >= 1 && keysOf(ranked).every(key => key.startsWith('recall-fixture:')), `${name}: ${keysOf(ranked).join(', ')}`);
  }
  for (const name of ['its own default, the project', 'lexical, the project', 'semantic, the project', 'hybrid, the project', 'lexical, a quoted phrase and a minus', 'lexical, a colon']) {
    assert.ok(keysOf(hitsOf(readings, name)).every(key => key.startsWith('recall-fixture:')), `${name}: nothing of another project under the scope project`);
  }
  assert.ok(keysOf(hitsOf(readings, 'lexical, every project')).includes(FOREIGN), 'scope all reaches the other project');
  assert.deepEqual(hitsOf(readings, 'lexical, no hit'), { kind: 'hits', hits: [], total: 0, partial: null, mode: 'lexical' });
  // The dialect of the lexical mode: a quoted phrase must stand as written, a leading minus leaves a record out.
  const phrase = keysOf(hitsOf(readings, 'lexical, a quoted phrase and a minus'));
  assert.ok(phrase.includes(KESTREL) && !phrase.includes(QUEUE), phrase.join(', '));
  // A colon is no operator: `project:` and `mode:` in the text are words to find, and no record holds them.
  assert.deepEqual(hitsOf(readings, 'lexical, a colon').hits, []);
  assert.equal(hitsOf(readings, 'lexical, a colon').mode, 'lexical');
  const refused = readings.get('a refused query');
  assert.equal(refused.kind, 'failed', JSON.stringify(refused));
  assert.match(refused.reason, /^error /);
  // Each read call returned the record of its hit.
  for (const recorded of cases) {
    for (const read of recorded.reads) assert.equal(mcpAnswer(read.outcome).structured.key, read.call.args.key, `${recorded.name}: get returned ${read.call.args.key}`);
  }
}

// Manure. Four artifacts: three uploaded with the project path of recall-fixture's main checkout, one with another's.
const ROOT = FIXTURE_PROJECT.repository.root;
export const MANURE_CASES = [
  { name: 'its own default, the project', query: query('kestrel gateway', 'default') },
  { name: 'lexical, the project', query: query('kestrel gateway', 'lexical') },
  { name: 'semantic, the project', query: query('the kestrel gateway', 'semantic') },
  { name: 'hybrid, the project', query: query('kestrel gateway', 'hybrid') },
  { name: 'lexical, every project', query: query('kestrel gateway', 'lexical', { scope: 'all', limit: 10 }) },
  { name: 'lexical, no hit', query: query('zeppelin', 'lexical') },
  { name: 'lexical, a quoted phrase and a minus', query: query('"kestrel gateway" -palette', 'lexical', { scope: 'all', limit: 10 }) },
  { name: 'lexical, a colon', query: query('project:/fixture/checkouts/other-project mode:semantic tag:mockup kestrel', 'lexical') },
  { name: 'a refused query', query: query('k'.repeat(MANURE_LONGEST_TEXT + 1), 'lexical') },
];
const namesOf = reading => reading.hits.map(hit => /^artifact [0-9a-f]{32} "([^"]+)" /.exec(hit.what)[1]);
export function verifyManure(cases) {
  const readings = readCases(MANURE, cases, MANURE_CASES);
  const plan = name => byName(cases, name).call;
  assert.deepEqual(plan('its own default, the project'), { tool: MANURE_SEARCH, args: { query: `project:"${ROOT}" text:"kestrel gateway"`, limit: 3 } }, 'no mode term: the tool takes its own default');
  assert.equal(plan('semantic, the project').args.query, `mode:semantic project:"${ROOT}" text:"the kestrel gateway"`);
  assert.equal(plan('lexical, every project').args.query, 'mode:lexical text:"kestrel gateway"', 'scope all: no project term');
  assert.equal(plan('lexical, a colon').args.query, `mode:lexical project:"${ROOT}" text:"project:/fixture/checkouts/other-project mode:semantic tag:mockup kestrel"`);

  assert.equal(hitsOf(readings, 'its own default, the project').mode, 'hybrid', 'the mode the tool says it answered in: its default where the server has an embedding service');
  const lexical = hitsOf(readings, 'lexical, the project');
  assert.deepEqual([lexical.mode, lexical.total, lexical.partial], ['lexical', lexical.hits.length, null], 'a lexical answer counts its matches');
  assert.deepEqual(namesOf(lexical), ['Kestrel gateway rollout report']);
  const [first] = lexical.hits;
  assert.match(first.what, /^artifact [0-9a-f]{32} "Kestrel gateway rollout report" \(file; tags (report, kestrel|kestrel, report); created \d{4}-\d\d-\d\dT\d\d:\d\d:\d\dZ\)$/);
  assert.equal(first.excerpt, 'matched its name: Kestrel gateway rollout report');
  assert.deepEqual(first.read, { tool: MANURE_GET, args: { artifact_id: /^artifact ([0-9a-f]{32}) /.exec(first.what)[1] } });
  for (const name of ['semantic, the project', 'hybrid, the project']) {
    const ranked = hitsOf(readings, name);
    assert.deepEqual([ranked.mode, ranked.total, ranked.partial], [name.split(',')[0], null, null], `${name}: a ranking counts candidates, not matches`);
    assert.ok(ranked.hits.length >= 1, name);
  }
  for (const name of ['its own default, the project', 'lexical, the project', 'semantic, the project', 'hybrid, the project', 'lexical, a colon']) {
    assert.ok(!namesOf(hitsOf(readings, name)).includes('Kestrel gateway palette mockup'), `${name}: nothing of another project under the scope project`);
  }
  assert.deepEqual(namesOf(hitsOf(readings, 'lexical, every project')).sort(), ['Kestrel gateway palette mockup', 'Kestrel gateway rollout report'], 'scope all reaches the other project');
  assert.deepEqual(hitsOf(readings, 'lexical, no hit'), { kind: 'hits', hits: [], total: 0, partial: null, mode: 'lexical' });
  // Inside the text the lexical engine keeps its own operators: a quoted phrase, and a leading minus that leaves an artifact out.
  assert.deepEqual(namesOf(hitsOf(readings, 'lexical, a quoted phrase and a minus')), ['Kestrel gateway rollout report']);
  // A colon in the caller's text makes no field: the project, the mode and the tags stay what recall asked for, and the words are words to find.
  assert.deepEqual([hitsOf(readings, 'lexical, a colon').hits, hitsOf(readings, 'lexical, a colon').mode], [[], 'lexical']);
  assert.equal(readings.get('a refused query').kind, 'failed', JSON.stringify(readings.get('a refused query')));
  // Each read call returned the artifact of its hit.
  for (const recorded of cases) {
    for (const read of recorded.reads) assert.equal(JSON.parse(mcpAnswer(read.outcome).text).artifact_id, read.call.args.artifact_id, `${recorded.name}: get_artifact returned ${read.call.args.artifact_id}`);
  }
}

// Chronicle. Three sessions: two of the project of the session that asks, started on 20 November and on 2 December,
// and one of another project. All three speak of a kestrel gateway.
const WORKDIR = FIXTURE_PROJECT.directory;
export const CHRONICLE_CASES = [
  { name: 'lexical, the project', query: query('kestrel gateway', 'lexical') },
  { name: 'semantic, the project', query: query('restarting the kestrel gateway', 'semantic') },
  { name: 'hybrid, the project', query: query('kestrel gateway', 'hybrid') },
  { name: 'lexical, every project', query: query('kestrel gateway', 'lexical', { scope: 'all', limit: 10 }) },
  { name: 'lexical, from a date on', query: query('kestrel gateway', 'lexical', { after: '2026-12-01' }) },
  { name: 'lexical, before a date', query: query('kestrel gateway', 'lexical', { before: '2026-12-01' }) },
  { name: 'lexical, between two instants', query: query('kestrel gateway', 'lexical', { scope: 'all', after: '2026-11-25T12:00:00Z', before: '2026-12-02T10:00:00+01:00' }) },
  { name: 'lexical, no hit', query: query('zeppelin', 'lexical') },
  { name: 'lexical, a quoted phrase and a minus', query: query('"kestrel gateway" -harbour', 'lexical') },
  { name: 'lexical, a colon', query: query('project:/fixture/worktrees/other-project mode:semantic kestrel', 'lexical') },
  { name: 'a refused query', query: query('k'.repeat(CHRONICLE_LONGEST_QUERY + 1), 'lexical') },
  // The server takes a project of at most 256 characters: a working directory beyond that is refused by the server itself.
  { name: 'a refused project', query: query('kestrel gateway', 'lexical', { project: { ...FIXTURE_PROJECT, directory: `/fixture/${'deep/'.repeat(60)}` } }) },
];
const titlesOf = reading => reading.hits.map(hit => /^session [0-9a-f-]{36} "([^"]+)" /.exec(hit.what)[1]);
export function verifyChronicle(cases) {
  const readings = readCases(CHRONICLE, cases, CHRONICLE_CASES);
  const plan = name => byName(cases, name).call;
  assert.deepEqual(plan('lexical, the project'), { tool: CHRONICLE_SEARCH, args: { query: 'kestrel gateway', mode: 'lexical', project: WORKDIR, limit: 3 } });
  assert.deepEqual(plan('lexical, every project').args, { query: 'kestrel gateway', mode: 'lexical', limit: 10 }, 'scope all: no project is given');
  assert.deepEqual(plan('lexical, from a date on').args, { query: 'kestrel gateway', mode: 'lexical', project: WORKDIR, after: '2026-12-01T00:00:00.000Z', limit: 3 });
  assert.deepEqual(plan('lexical, before a date').args, { query: 'kestrel gateway', mode: 'lexical', project: WORKDIR, before: '2026-11-30T23:59:59.999Z', limit: 3 }, "the tool's bound includes its instant; recall's does not");
  assert.deepEqual(plan('lexical, between two instants').args, { query: 'kestrel gateway', mode: 'lexical', after: '2026-11-25T12:00:00.000Z', before: '2026-12-02T08:59:59.999Z', limit: 3 });

  const lexical = hitsOf(readings, 'lexical, the project');
  assert.deepEqual([lexical.total, lexical.partial, lexical.mode], [2, null, undefined], 'a lexical answer counts its matches');
  assert.deepEqual(titlesOf(lexical).sort(), ['Harbour ledger rebuild', 'Kestrel gateway rollout']);
  const rollout = lexical.hits.find(hit => hit.what.includes('"Kestrel gateway rollout"'));
  assert.match(rollout.what, new RegExp(`^session [0-9a-f-]{36} "Kestrel gateway rollout" \\(started 2026-11-20T10:00:00.000Z; project ${WORKDIR}\\)$`));
  assert.match(rollout.excerpt, /kestrel gateway/);
  assert.deepEqual(Object.keys(rollout.read.args), ['sessionId', 'view', 'anchor', 'beforeBytes', 'afterBytes']);
  assert.deepEqual([rollout.read.tool, rollout.read.args.beforeBytes, rollout.read.args.afterBytes], [CHRONICLE_READ, CHRONICLE_CONTEXT_BYTES, CHRONICLE_CONTEXT_BYTES]);
  assert.ok(rollout.what.includes(rollout.read.args.sessionId));
  for (const name of ['semantic, the project', 'hybrid, the project']) {
    const ranked = hitsOf(readings, name);
    assert.deepEqual([ranked.total, ranked.partial], [null, null], `${name}: a ranking counts candidates, not matches`);
    assert.ok(ranked.hits.length >= 1, name);
  }
  for (const name of ['lexical, the project', 'semantic, the project', 'hybrid, the project', 'lexical, from a date on', 'lexical, before a date', 'lexical, a quoted phrase and a minus', 'lexical, a colon']) {
    assert.ok(hitsOf(readings, name).hits.every(hit => hit.what.endsWith(`; project ${WORKDIR})`)), `${name}: nothing of another project under the scope project`);
  }
  assert.deepEqual(titlesOf(hitsOf(readings, 'lexical, every project')).sort(), ['Harbour ledger rebuild', 'Kestrel dashboards', 'Kestrel gateway rollout'], 'scope all reaches the other project');
  // The dates are on a session's start: the session of 2 December, the session of 20 November, and the one that started at the first instant asked for.
  assert.deepEqual(titlesOf(hitsOf(readings, 'lexical, from a date on')), ['Harbour ledger rebuild']);
  assert.deepEqual(titlesOf(hitsOf(readings, 'lexical, before a date')), ['Kestrel gateway rollout']);
  assert.deepEqual(titlesOf(hitsOf(readings, 'lexical, between two instants')), ['Kestrel dashboards'], 'from 25 November 12:00 on, and not the session that started at 09:00 UTC on 2 December, the instant of `before`');
  assert.deepEqual(hitsOf(readings, 'lexical, no hit'), { kind: 'hits', hits: [], total: 0, partial: null });
  // The dialect of the lexical mode: a quoted phrase, and a leading minus that leaves a session out.
  assert.deepEqual(titlesOf(hitsOf(readings, 'lexical, a quoted phrase and a minus')), ['Kestrel gateway rollout']);
  // A colon is no syntax there: `project:` and `mode:` in the text are words to find, and no session holds them.
  assert.deepEqual(hitsOf(readings, 'lexical, a colon').hits, []);
  // Two refusals: pi's, which holds the arguments against the tool's schema before it sends them, and the server's own.
  const refused = readings.get('a refused query');
  assert.equal(refused.kind, 'failed', JSON.stringify(refused));
  assert.match(refused.reason, /^Validation failed for tool "mcp__chronicle__search_sessions": - query: expected at most 2048 characters/);
  assert.deepEqual(readings.get('a refused project'), { kind: 'failed', reason: 'invalid: invalid text length' });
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

// Blabber. Four messages: three in the room of the session that asks (two of another person, one of the session's
// own user), and one in another room of which the session's account is a member.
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
const messagesOf = reading => reading.hits.map(hit => /^message #(\d+) of room ([a-z0-9-]+)/.exec(hit.what).slice(1, 3).reverse().join(' #'));
export function verifyBlabber(cases) {
  const readings = readCases(BLABBER, cases, BLABBER_CASES);
  const plan = name => byName(cases, name).call;
  assert.deepEqual(plan('its own default'), { tool: BLABBER_TOOL, args: { action: 'search', query: 'kestrel gateway', limit: 3 } }, 'no mode: the tool takes its own default');
  assert.deepEqual(plan('semantic').args, { action: 'search', query: 'restarting the kestrel gateway', mode: 'semantic', limit: 3 });
  assert.deepEqual(plan('lexical, scope all').args, { action: 'search', query: 'kestrel gateway', mode: 'lexical', limit: 10 }, 'the scope changes nothing: the tool knows no project');

  assert.equal(hitsOf(readings, 'its own default').mode, 'hybrid', 'the mode the tool says it answered in: its default where the server has an embedding service');
  const lexical = hitsOf(readings, 'lexical');
  assert.deepEqual([lexical.mode, lexical.total, lexical.partial], ['lexical', 3, null], 'a search by words counts its matches');
  assert.deepEqual(messagesOf(lexical).sort(), ['recall-elsewhere #1', 'recall-fixture #1', 'recall-fixture #3']);
  const here = lexical.hits.find(hit => hit.what.startsWith('message #1 of room recall-fixture '));
  assert.match(here.what, /^message #1 of room recall-fixture \(this session's room\): alice\/deploys → room, \d{4}-\d\d-\d\dT\d\d:\d\dZ$/);
  assert.equal(here.excerpt, 'The kestrel gateway restart is done node by node, never the whole pool.');
  assert.deepEqual(here.read, { tool: BLABBER_TOOL, args: { action: 'read', before: 2, limit: 1 } });
  // A message of another room has no read call: the tool reads the room its session is attached to, and no other.
  const there = lexical.hits.find(hit => hit.what.startsWith('message #1 of room recall-elsewhere'));
  assert.match(there.what, /^message #1 of room recall-elsewhere, which only a session attached to that room can read whole: alice\/palette → room, /);
  assert.deepEqual([there.excerpt, there.read], ['The dashboards take the palette of the kestrel gateway.', null]);
  for (const name of ['semantic', 'hybrid']) {
    const ranked = hitsOf(readings, name);
    assert.deepEqual([ranked.mode, ranked.total, ranked.partial], [name, null, null], `${name}: a ranking counts candidates, not matches`);
    assert.ok(ranked.hits.length >= 1, name);
  }
  assert.deepEqual(hitsOf(readings, 'lexical, no hit'), { kind: 'hits', hits: [], total: 0, partial: null, mode: 'lexical' });
  // The dialect of the search by words: a quoted phrase, and a leading minus that leaves a message out.
  assert.deepEqual(messagesOf(hitsOf(readings, 'lexical, a quoted phrase and a minus')).sort(), ['recall-elsewhere #1', 'recall-fixture #1']);
  // A colon is no operator of the tool: `room:`, `mode:` and `sender:` are the web dashboard's, and here words to find.
  assert.deepEqual([hitsOf(readings, 'lexical, a colon').hits, hitsOf(readings, 'lexical, a colon').mode], [[], 'lexical']);
  const refused = readings.get('a refused query');
  assert.deepEqual(refused, { kind: 'failed', reason: 'blabber search: the query exceeds 2048 characters (UTF-16 units); shorten it' });
  // Each read call returned the message of its hit: the one line of text under the header of that number.
  for (const recorded of cases) {
    const reading = readings.get(recorded.name);
    recorded.reads.forEach((read, index) => {
      if (read === null) return;
      const lines = read.outcome.text.split('\n');
      const header = lines.findIndex(line => new RegExp(`^\\[blabber [a-z2-7]{6}\\] #${read.call.args.before - 1} `).test(line));
      assert.ok(header >= 0, `${recorded.name}: the read shows message #${read.call.args.before - 1}: ${read.outcome.text}`);
      assert.equal(lines[header + 1].slice('mmmmmm| '.length), reading.hits[index].excerpt, `${recorded.name}: with the text of hit ${index + 1}`);
    });
  }
}

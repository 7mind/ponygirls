// The cases of the remote sources and what each must come to: used by the recording scripts of tests/real/, which
// put these queries to the real servers and fail when an answer no longer reads as expected, and by the check, which
// reads the recorded answers.
import assert from 'node:assert/strict';
import { mcpAnswer } from '../src/mcp.ts';
import { HAYSTACK, HAYSTACK_GET, HAYSTACK_LONGEST_QUERY, HAYSTACK_RETRIEVE } from '../src/haystack.ts';

/** The project of the session that the cases ask from, and the working directory it has. */
export const FIXTURE_PROJECT = { directory: '/fixture/checkouts/recall-fixture', repository: { kind: 'named', name: 'recall-fixture' } };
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

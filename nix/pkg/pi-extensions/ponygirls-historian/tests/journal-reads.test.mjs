// What a pane of the journal reads from the store: the last sequence number, the episodes as rows, the revisions of one.
import assert from 'node:assert/strict';
import test from 'node:test';
import { DatabaseSync } from 'node:sqlite';
import { existsSync } from 'node:fs';
import { join } from 'node:path';
import { journalIn, scratch } from './recall-fixtures.mjs';

const fixture = t => journalIn(t, scratch(t, 'journal-reads'), '/fixture/project');
/** A row as the list of episodes has it, from a whole revision. */
const headOf = revision => ({ episodeId: revision.episodeId, title: revision.title, kind: revision.kind, status: revision.status, revision: revision.revision, recordedAt: revision.recordedAt });
/** Three episodes by two sessions; the first one begun was revised last, by the other session. */
function threeEpisodes(journal) {
  const first = journal.begin('session-a', 'Cache warm-up', ['The cache was warmed before the run']);
  const second = journal.publish('session-b', [{ episodeId: null, expectedRevision: 0, title: 'Deploy of the gateway', kind: 'deployment', status: 'succeeded',
    claims: [{ section: 'outcome', basis: 'reported', text: 'The gateway answered on port 8443' }] }])[0];
  const third = journal.begin('session-a', 'Flaky upload test', ['The upload test failed twice', 'A retry passed']);
  const revised = journal.revise('session-b', first, 'Cache warm-up, measured', ['Warm-up took 41 seconds']);
  return { first, second, third, revised };
}
/** Changes the body of one revision through a connection of the test's own, as another build of the Historian might have written it. */
function rewrite(journal, revision, change) {
  const database = new DatabaseSync(join(journal.directory, 'journal.sqlite'));
  try {
    const body = JSON.parse(String(database.prepare('SELECT body FROM revisions WHERE episode=? AND revision=?').get(revision.episodeId, revision.revision).body));
    database.prepare('UPDATE revisions SET body=? WHERE episode=? AND revision=?').run(JSON.stringify(change(body)), revision.episodeId, revision.revision);
  } finally { database.close(); }
}

test('the last sequence number is 0 without a revision and another one after every revision', t => {
  const journal = fixture(t);
  assert.equal(journal.store.lastSequence(), 0);
  const seen = [0];
  const first = journal.begin('session-a', 'Cache warm-up', ['The cache was warmed before the run']);
  seen.push(journal.store.lastSequence());
  journal.revise('session-a', first, 'Cache warm-up', ['Warm-up took 41 seconds']);
  seen.push(journal.store.lastSequence());
  journal.begin('session-b', 'Flaky upload test', ['The upload test failed twice']);
  seen.push(journal.store.lastSequence());
  assert.deepEqual(seen, [...seen].sort((a, b) => a - b), 'it only grows');
  assert.equal(new Set(seen).size, seen.length, 'every revision changes it');
  // A commit that records nothing is no revision: a pane has nothing to read again.
  journal.publish('session-a', []);
  assert.equal(journal.store.lastSequence(), seen.at(-1));
});

test('the rows of the episodes are the latest revision of each without its claims, the newest first', t => {
  const journal = fixture(t);
  assert.deepEqual(journal.store.episodeHeads(null), []);
  const { second, third, revised } = threeEpisodes(journal);
  assert.deepEqual(journal.store.episodeHeads(null), [headOf(revised), headOf(third), headOf(second)]);
  assert.deepEqual(journal.store.episodeHeads(null)[0], { episodeId: revised.episodeId, title: 'Cache warm-up, measured', kind: 'experiment', status: 'ongoing', revision: 2, recordedAt: revised.recordedAt });
  // The same episodes in the same order as the whole latest revisions that the recall tool reads.
  assert.deepEqual(journal.store.episodeHeads(null), journal.store.latest().map(headOf));
});

test('the rows of one session are the episodes that it wrote a revision of, also one that another session revised later', t => {
  const journal = fixture(t);
  const { second, third, revised } = threeEpisodes(journal);
  // session-a began the first episode and session-b revised it: it is an episode of both, by its latest revision.
  assert.deepEqual(journal.store.episodeHeads('session-a'), [headOf(revised), headOf(third)]);
  assert.deepEqual(journal.store.episodeHeads('session-b'), [headOf(revised), headOf(second)]);
  assert.deepEqual(journal.store.episodeHeads('session-c'), []);
  // A session is matched whole, and as text: nothing of it is read as a pattern or as SQL.
  for (const other of ['session-', 'session-%', 'session-_', "session-a' OR '1'='1", '']) assert.deepEqual(journal.store.episodeHeads(other), [], JSON.stringify(other));
});

test('the revisions of an episode are all of them, whole, the newest first; an episode that the journal does not have has none', t => {
  const journal = fixture(t);
  const { first, second, revised } = threeEpisodes(journal);
  assert.deepEqual(journal.store.revisions(first.episodeId), [revised, first]);
  assert.deepEqual(journal.store.revisions(second.episodeId), [second]);
  assert.deepEqual(journal.store.revisions(first.episodeId).map(revision => [revision.revision, revision.owner, revision.title, revision.claims.map(claim => claim.text)]),
    [[2, 'session-b', 'Cache warm-up, measured', ['Warm-up took 41 seconds']], [1, 'session-a', 'Cache warm-up', ['The cache was warmed before the run']]]);
  assert.deepEqual(journal.store.revisions('no-such-episode'), []);
});

test('a title or a claim that redaction made longer than the bounds of an answer is read as it is', t => {
  const journal = fixture(t);
  const long = journal.begin('session-a', 'A title', ['A claim']);
  rewrite(journal, long, body => ({ ...body, title: 't'.repeat(400), claims: body.claims.map(claim => ({ ...claim, text: 'c'.repeat(9000) })) }));
  assert.equal(journal.store.episodeHeads(null)[0].title.length, 400);
  assert.equal(journal.store.revisions(long.episodeId)[0].claims[0].text.length, 9000);
});

test('a revision with a value that this build does not know is refused, with nothing of the record in the reason', t => {
  const SECRET = 'RETAINED_TEXT_MARKER';
  const changes = {
    'an unknown status': body => ({ ...body, status: 'paused' }),
    'an unknown kind': body => ({ ...body, kind: 'rumour' }),
    'a title that is no text': body => ({ ...body, title: { text: SECRET } }),
    'a time that is no instant': body => ({ ...body, recordedAt: `${SECRET} o'clock` }),
  };
  const inClaims = {
    'an unknown section': body => ({ ...body, claims: [{ ...body.claims[0], section: 'gossip' }] }),
    'an unknown basis': body => ({ ...body, claims: [{ ...body.claims[0], basis: 'hearsay' }] }),
    'a claim that is no text': body => ({ ...body, claims: [{ ...body.claims[0], text: [SECRET] }] }),
    'evidence that is no list of references': body => ({ ...body, claims: [{ ...body.claims[0], evidence: { ref: SECRET } }] }),
    'claims that are no list': body => ({ ...body, claims: SECRET }),
    'an owner that is no text': body => ({ ...body, owner: 7 }),
  };
  const refused = read => { try { read(); } catch (error) { return error.message; } assert.fail('not refused'); };
  for (const [name, change] of Object.entries({ ...changes, ...inClaims })) {
    const journal = fixture(t);
    const episode = journal.begin('session-a', `A title with ${SECRET}`, [`A claim with ${SECRET}`]);
    rewrite(journal, episode, change);
    assert.equal(refused(() => journal.store.revisions(episode.episodeId)), 'Invalid retained revision', name);
    // The list reads the title, the kind, the status and the time of a revision and none of its claims.
    if (name in changes) assert.equal(refused(() => journal.store.episodeHeads(null)), 'Invalid retained revision', name);
    else assert.equal(journal.store.episodeHeads(null).length, 1, name);
  }
});

test('reading opens and creates nothing, and leaves the journal as it is', t => {
  const journal = fixture(t);
  const { first } = threeEpisodes(journal);
  const database = new DatabaseSync(join(journal.directory, 'journal.sqlite'), { readOnly: true });
  t.after(() => database.close());
  const changes = () => Number(database.prepare('PRAGMA data_version').get().data_version);
  const before = changes();
  journal.store.lastSequence(); journal.store.episodeHeads(null); journal.store.episodeHeads('session-a'); journal.store.revisions(first.episodeId);
  assert.equal(changes(), before, 'no read committed anything');
  assert.equal(existsSync(journal.searchDirectory), false, 'no read opened the search index');
  // The check itself: a commit is seen.
  journal.begin('session-a', 'One more episode', ['A claim']);
  assert.notEqual(changes(), before);
});

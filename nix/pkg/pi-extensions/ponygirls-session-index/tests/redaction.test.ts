// Redaction: what the README says is redacted reaches no index and no text read back; what it says is not
// redacted stays; and an index knows which rules its texts were made by.
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { join } from 'node:path';
import test from 'node:test';
import { partDocuments } from '../src/engine.ts';
import type { SearchIndex } from '@ponygirls/pi-search';
import { groupOf } from '../src/keys.ts';
import { SOURCES_SHA256 } from '@ponygirls/chronicle-privacy/identity.js';
import { OWN_RULE_SOURCES, identityOf, repositoryRedaction, type Redaction } from '../src/redaction.ts';
import { openSessionIndex, type SessionIndex } from '../src/session-index.ts';
import { Corpus, MARKER, NO_REDACTION, Random, assistant, compaction, entries, header, holdingBench, stateOf, text, thinking, toolCall, toolResult, user, withScratch, write } from './support.ts';

const EVERYWHERE = { kind: 'all' } as const;
const PAGE = { limit: 10, offset: 0 };
const BASE64_RUN = 'QUJD'.repeat(64) + 'zzrun';
const NESTING_BEYOND_THE_COLLECTOR = 70;

/** Each secret is one word that stands in the file only where one of the two sets of rules redacts. */
const SECRETS = ['zzfieldpassword', 'zzfieldapikey', 'zzfieldtoken', 'zzfieldauthorization', 'zzdatafield', 'zzembedded', 'zzbearer', 'zzbasic', 'zzassigned',
  'zzprivatekey', 'zzurlpassword', 'zzdatauri', 'zzrun', 'zzdeep'];

const keysOf = (index: SearchIndex, session: SessionIndex): string[] => session.catalogue.files().flatMap((file) => {
  const answer = index.literalCandidates(MARKER, { kind: 'groups', groups: new Set([groupOf(file.id)]) });
  return answer.kind === 'narrowed' ? [...answer.keys] : [];
});

test('what the two sets of rules redact reaches no index and no text read back; another secret stays', async () => {
  await withScratch(async (scratch) => {
    const corpus = new Corpus(scratch);
    let deep: unknown = 'zzdeep';
    for (let depth = 0; depth < NESTING_BEYOND_THE_COLLECTOR; depth++) deep = { inner: deep };
    write(corpus.mainPath('--project--', 'secrets'), [
      header('secrets', scratch),
      // The collector's rules: credential fields, a string `data` field, JSON inside a string, a data URI, a base64 run.
      assistant(1, [
        toolCall('login', { marker: MARKER, password: 'zzfieldpassword', nested: { api_key: 'zzfieldapikey', access_token: 'zzfieldtoken' }, Authorization: 'zzfieldauthorization', data: 'zzdatafield', kept: 'plainargument' }),
        toolCall('deep', { marker: MARKER, deep }),
        text(`${MARKER} picture data:image/png;base64,enp6ZGF0YXVyaQzzdatauri and a run ${BASE64_RUN} keptword`),
      ]),
      toolResult(2, JSON.stringify({ marker: MARKER, secret: 'zzembedded', shown: 'plainresult' })),
      // The Historian's rules: a bearer or basic credential, an assignment, a private key, a password in a URL.
      toolResult(3, `${MARKER} curl -H "Authorization: Bearer zzbearer" then Basic zzbasic then export API_TOKEN=zzassigned done`),
      user(4, `${MARKER} -----BEGIN OPENSSH PRIVATE KEY-----\nzzprivatekey\n-----END OPENSSH PRIVATE KEY----- and https://deploy:zzurlpassword@example.org/path`),
      assistant(5, [thinking(`${MARKER} the passphrase is zzunrecognised, said in plain words`)]),
      compaction(6, `${MARKER} nothing secret plainsummary`),
    ]);
    const redaction = repositoryRedaction();
    const made = holdingBench({ root: join(scratch, 'index'), agentDirectory: corpus.agentDirectory, redaction });
    try {
      await made.pass('everything');
      const { conversation, activity, catalogue } = made.index;
      for (const index of [conversation, activity]) {
        for (const secret of SECRETS) {
          assert.equal(index.words(secret, EVERYWHERE, PAGE).total, 0, `${secret} is a word of no document`);
          assert.deepEqual(index.literalCandidates(secret, EVERYWHERE), { kind: 'narrowed', keys: new Set() }, `${secret} is in no document`);
        }
      }
      const texts = [...keysOf(conversation, made.index), ...keysOf(activity, made.index)].map((key) => {
        const read = made.index.read(key);
        assert.ok(read !== null);
        return read.text;
      });
      assert.equal(texts.length, partDocuments(conversation) + partDocuments(activity));
      for (const read of texts) for (const secret of SECRETS) assert.ok(!read.includes(secret), `${secret} is in no text read back`);
      // What was not secret is still there, around what was redacted.
      for (const [index, word] of [[activity, 'plainargument'], [conversation, 'keptword'], [activity, 'plainresult'], [conversation, 'plainsummary']] as const) {
        assert.equal(index.words(word, EVERYWHERE, PAGE).total, 1, `${word} is indexed`);
      }
      // A value nested deeper than the collector walks is not indexed at all, and the catalogue counts it.
      assert.equal(catalogue.files()[0]!.unreadableParts, 1);
      // A secret that neither set of rules recognises stays, as it stays in the session file.
      assert.equal(activity.words('zzunrecognised', EVERYWHERE, PAGE).total, 1);
    } finally {
      made.close();
    }
  });
});

test('the identity of the rules is that of their sources: another byte in any of them is another identity', () => {
  const sources = OWN_RULE_SOURCES.map((source) => readFileSync(new URL(source, new URL('../src/redaction.ts', import.meta.url))));
  // The rule for guarded tool results is one of them: an index built without it is of another identity.
  assert.deepEqual(OWN_RULE_SOURCES, ['../../ponygirls-historian/src/evidence.ts', './redaction.ts', './parts.ts', './guarded.ts']);
  const identity = repositoryRedaction().identity;
  assert.equal(identity, identityOf(SOURCES_SHA256, sources), 'the identity in use is made of the collector\'s digest and of the files as they are');
  assert.match(SOURCES_SHA256, /^[0-9a-f]{64}$/);
  const others = new Set([identity, identityOf(`${SOURCES_SHA256.slice(1)}0`, sources)]);
  for (const at of sources.keys()) others.add(identityOf(SOURCES_SHA256, sources.map((source, index) => index === at ? Buffer.concat([source, Buffer.from(' ')]) : source)));
  // A byte moved from the end of one source to the beginning of the next is another identity too.
  others.add(identityOf(SOURCES_SHA256, [sources[0]!.subarray(0, -1), Buffer.concat([sources[0]!.subarray(-1), sources[1]!]), ...sources.slice(2)]));
  assert.equal(others.size, sources.length + 3);
});

test('an index built under one identity of the rules and opened under another ends as a fresh build under the other', async () => {
  await withScratch(async (scratch) => {
    const corpus = new Corpus(scratch);
    const random = new Random(7);
    write(corpus.mainPath('--project--', 'one'), [header('one', scratch), user(1, `${MARKER} the codeword is harbour`), ...entries(random, 2, 30)]);
    write(corpus.subagentPath('one', 'agent', 'two'), [header('two', scratch), ...entries(random, 1, 30)]);
    const later: Redaction = { identity: 'later rules', text: (value) => value.replaceAll('harbour', '[GONE]'), json: (value) => JSON.stringify(value).replaceAll('harbour', '[GONE]') };

    const first = holdingBench({ root: join(scratch, 'index'), agentDirectory: corpus.agentDirectory });
    await first.pass('everything');
    const oldKeys = [...keysOf(first.index.conversation, first.index), ...keysOf(first.index.activity, first.index)];
    assert.ok(oldKeys.length > 60);
    assert.equal(first.index.catalogue.texts(), NO_REDACTION.identity);
    first.indexer.release();
    first.close();

    // At every step of the worker under the later rules, a reader under them gets no text of the earlier ones.
    const reader = openSessionIndex(join(scratch, 'index'), later);
    let looks = 0;
    const second = holdingBench({
      root: join(scratch, 'index'), agentDirectory: corpus.agentDirectory, redaction: later, holder: 'worker-two',
      observe: () => {
        looks += 1;
        for (const key of oldKeys) {
          const read = reader.read(key);
          assert.ok(read === null || !read.text.includes('harbour'), 'no text of the earlier rules is read back');
        }
      },
    });
    try {
      await second.pass('everything');
      assert.ok(looks > 10);
      assert.equal(second.index.catalogue.texts(), later.identity);
      for (const key of oldKeys) assert.equal(reader.read(key), null, 'the files were given new ids');
      assert.equal(second.index.conversation.words('harbour', EVERYWHERE, PAGE).total + second.index.activity.words('harbour', EVERYWHERE, PAGE).total, 0);

      const fresh = holdingBench({ root: join(scratch, 'fresh'), agentDirectory: corpus.agentDirectory, redaction: later });
      try {
        await fresh.pass('everything');
        assert.deepEqual(stateOf(second.index, corpus), stateOf(fresh.index, corpus));
      } finally {
        fresh.close();
      }

      // A reader that still redacts by the earlier rules gets nothing where the two differ, never the other text.
      const stale = openSessionIndex(join(scratch, 'index'), NO_REDACTION);
      try {
        const newKeys = [...keysOf(second.index.conversation, second.index), ...keysOf(second.index.activity, second.index)];
        const differing = newKeys.filter((key) => reader.read(key)!.text.includes('[GONE]'));
        assert.ok(differing.length > 0);
        for (const key of newKeys) assert.deepEqual(stale.read(key), differing.includes(key) ? null : reader.read(key));
      } finally {
        stale.close();
      }
    } finally {
      reader.close();
      second.close();
    }
  });
});

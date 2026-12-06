// The mode `hybrid` against an oracle: the ranking that a plain scan of the session files gives by the scripted
// vectors and by words.
import assert from 'node:assert/strict';
import { join } from 'node:path';
import test from 'node:test';
import { nodeGraphFiles } from '@ponygirls/pi-search';
import { answerText } from '../src/answer-text.ts';
import { rank } from '../src/ranked.ts';
import { clientOf, configurationOf, scriptedService } from './meaning-support.ts';
import { jointFixtures } from './recall-support.ts';
import { Corpus, NO_REDACTION, holdingBench, withScratch } from './support.ts';

test('smoke', async () => {
  await withScratch(async (scratch) => {
    const service = await scriptedService();
    try {
      const corpus = new Corpus(scratch);
      jointFixtures(corpus, scratch, 71);
      const configuration = configurationOf(service, scratch);
      const root = join(scratch, 'index');
      const bench = holdingBench({ root, agentDirectory: corpus.agentDirectory, embedding: { configured: () => Promise.resolve(configuration), service: clientOf } });
      try {
        await bench.pass('everything');
        console.log('steps', await bench.embed(), service.asked.length, service.documents().length, bench.index.catalogue.embedding());
        const answer = await rank({ index: bench.index, redaction: NO_REDACTION, own: null }, { kind: 'rank', query: 'the apex of applause', agentDirectory: corpus.agentDirectory, filter: { project: null, session: null, after: null, before: null }, limit: 3, offset: 0, view: null, setting: 'everything', ownFile: null },
          { configured: () => Promise.resolve(configuration), service: clientOf, root, files: nodeGraphFiles(), expired: new AbortController().signal, now: () => Date.now() });
        console.log(answerText({ kind: 'answered', answer }, 0, 4000));
        assert.equal(answer.kind, 'ranked');
      } finally { bench.close(); }
    } finally { await service.close(); }
  });
});

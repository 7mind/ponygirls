// The worker as the process that `startWorker` starts, on an account whose search settings name the scripted
// embedding service: it reads the settings itself, embeds, saves its graph and gives the lease back; and the
// state of the search by meaning as a process of its own reads it.
import assert from 'node:assert/strict';
import { join } from 'node:path';
import test from 'node:test';
import { WALL_CLOCK, inProcess } from '../src/asking.ts';
import { readCatalogue } from '../src/catalogue.ts';
import { MEANING_THREAD, type MeaningAsked, type MeaningState } from '../src/meaning-state.ts';
import { QUESTION_BOUND_MILLISECONDS } from '../src/question.ts';
import { startWorker } from '../src/worker-host.ts';
import { scriptedService, writeSettings } from './meaning-support.ts';
import { Corpus, header, toolResult, user, withScratch, write } from './support.ts';

const POLL_MILLISECONDS = 50;
/** A bound on each wait of this file; the worker looks at the files every five seconds. */
const WAIT_MILLISECONDS = 60_000;

async function until(what: string, holds: () => boolean): Promise<void> {
  const deadline = Date.now() + WAIT_MILLISECONDS;
  while (!holds()) {
    if (Date.now() > deadline) throw new Error(`waited ${WAIT_MILLISECONDS} ms for: ${what}`);
    await new Promise((resolve) => { setTimeout(resolve, POLL_MILLISECONDS); });
  }
}

test('a started worker reads the account\'s search settings, embeds the conversation in its own process and saves a graph; the state is read in a process of its own without a request', async () => {
  await withScratch(async (scratch) => {
    const service = await scriptedService();
    const corpus = new Corpus(scratch);
    const texts = Array.from({ length: 40 }, (_unused, at) => `alpha bravo passage ${at}`);
    write(corpus.mainPath('--project--', 'one'), [header('one', scratch), ...texts.map((text, at) => user(at + 1, text)), toolResult(90, 'a tool result that is not embedded')]);
    writeSettings(corpus.agentDirectory, service);
    const root = join(scratch, 'index');
    const worker = startWorker({ root, agentDirectory: corpus.agentDirectory, setting: 'everything' });
    try {
      const complete = (): boolean => {
        const catalogue = readCatalogue(root);
        if (catalogue === null) return false;
        try { return catalogue.embedding().complete; } finally { catalogue.close(); }
      };
      await until('the worker to have embedded the conversation', complete);
      assert.deepEqual([...service.documents()].sort(), [...texts].sort(), 'every part of the conversation, each once, and nothing else');
      const asked = service.asked.length;
      const read = await inProcess<MeaningAsked, MeaningState | null>({ root, agentDirectory: corpus.agentDirectory }, MEANING_THREAD, QUESTION_BOUND_MILLISECONDS, WALL_CLOCK, new AbortController().signal);
      assert.ok(read.kind === 'answered' && read.answer !== null && read.answer.graph !== null && read.answer.graph.saved !== null, JSON.stringify(read));
      assert.deepEqual([read.answer.service, read.answer.model?.name, read.answer.chunks, read.answer.withVector, read.answer.graph.saved.vectors, read.answer.graph.newer, read.answer.recorded.complete, read.answer.recorded.unembedded, read.answer.recorded.failure],
        [true, 'scripted/model', texts.length, texts.length, texts.length, 0, true, 0, null]);
      assert.equal(service.asked.length, asked, 'the reading asked the service nothing');
      const none = await inProcess<MeaningAsked, MeaningState | null>({ root: join(scratch, 'no-index'), agentDirectory: corpus.agentDirectory }, MEANING_THREAD, QUESTION_BOUND_MILLISECONDS, WALL_CLOCK, new AbortController().signal);
      assert.deepEqual(none, { kind: 'answered', answer: null });
    } finally {
      const exit = await worker.stop();
      await service.close();
      assert.deepEqual([exit.code, exit.signal], [0, null], exit.diagnostics);
    }
    const catalogue = readCatalogue(root);
    assert.ok(catalogue !== null);
    try { assert.equal(catalogue.lease(), null, 'the worker gave the lease back'); } finally { catalogue.close(); }
  });
});

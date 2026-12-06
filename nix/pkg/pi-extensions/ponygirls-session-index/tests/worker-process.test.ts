// The worker as the process that `startWorker` starts: it indexes outside the process that hosts it, at a lowered
// priority, carries out a change of the setting, and ends when it is told to, when its host is gone, and when it fails.
import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { chmodSync, existsSync, mkdirSync, readdirSync } from 'node:fs';
import { constants, getPriority } from 'node:os';
import { join } from 'node:path';
import test from 'node:test';
import { partDocuments } from '../src/engine.ts';
import { fileURLToPath } from 'node:url';
import { repositoryRedaction } from '../src/redaction.ts';
import { openSessionIndex, type SessionIndex } from '../src/session-index.ts';
import type { Origin } from '../src/setting.ts';
import { STOP_GRACE_MILLISECONDS, WORKER_ENVIRONMENT, WORKER_HEAP_MEGABYTES, startWorker } from '../src/worker-host.ts';
import { WORKER_PRIORITY } from '../src/worker-protocol.ts';
import { Corpus, Random, append, entries, expectedDocuments, header, stateOf, withScratch, write } from './support.ts';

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
const alive = (pid: number): boolean => { try { process.kill(pid, 0); return true; } catch { return false; } };

function corpusOf(scratch: string): { corpus: Corpus; files: Array<{ path: string; origin: Origin }> } {
  const corpus = new Corpus(scratch);
  const random = new Random(51);
  const files: Array<{ path: string; origin: Origin }> = [{ path: corpus.mainPath('--project--', 'one'), origin: 'main' }, { path: corpus.subagentPath('one', 'agent', 'two'), origin: 'subagent' }];
  write(files[0]!.path, [header('one', scratch), ...entries(random, 1, 60)]);
  write(files[1]!.path, [header('two', scratch), ...entries(random, 1, 60)]);
  return { corpus, files };
}
const documents = (index: SessionIndex): number => partDocuments(index.conversation) + partDocuments(index.activity);

test('the constants of the process: the lowest priority, a heap of 512 MB, ten seconds to stop', () => {
  assert.equal(WORKER_PRIORITY, constants.priority.PRIORITY_LOW);
  assert.equal(WORKER_HEAP_MEGABYTES, 512);
  assert.equal(STOP_GRACE_MILLISECONDS, 10_000);
  assert.deepEqual(WORKER_ENVIRONMENT, ['PATH', 'HOME', 'XDG_CONFIG_HOME']);
});

test('a started worker indexes in a process of its own at the lowest priority, follows a change of the setting and of the files, and gives the lease back when told to stop', async () => {
  await withScratch(async (scratch) => {
    const { corpus, files } = corpusOf(scratch);
    const root = join(scratch, 'index');
    const redaction = repositoryRedaction();
    const worker = startWorker({ root, agentDirectory: corpus.agentDirectory, setting: 'conversation-and-main-activity' });
    let index: SessionIndex | null = null;
    try {
      assert.ok(worker.pid !== undefined && worker.pid !== process.pid);
      const opened = index = openSessionIndex(root, redaction);
      const expected = (setting: 'conversation-and-main-activity' | 'everything') => expectedDocuments(corpus, files, setting, redaction);
      const total = (setting: 'conversation-and-main-activity' | 'everything'): number => expected(setting).conversation.length + expected(setting).activity.length;

      await until('the first build', () => documents(opened) === total('conversation-and-main-activity') && opened.catalogue.progress('conversation-and-main-activity').unread.files === 0);
      const lease = opened.catalogue.lease();
      assert.ok(lease !== null && lease.pid === worker.pid);
      assert.notEqual(getPriority(process.pid), WORKER_PRIORITY, 'the process that started the worker keeps its own priority');
      assert.equal(getPriority(worker.pid), WORKER_PRIORITY);
      // On Linux a priority is a thread's: the runtime's own threads, the collector's among them, are lowered too.
      if (existsSync(`/proc/${worker.pid}/task`)) {
        const threads = readdirSync(`/proc/${worker.pid}/task`);
        assert.ok(threads.length > 1);
        for (const thread of threads) assert.equal(getPriority(Number(thread)), WORKER_PRIORITY, 'every thread of the worker');
      }
      assert.equal(opened.catalogue.files().every((file) => file.project === scratch), true, 'the project is the one Git and the directories give');

      worker.setSetting('everything');
      await until('the change of the setting', () => documents(opened) === total('everything') && opened.catalogue.setting() === 'everything');
      append(files[0]!.path, entries(new Random(52), 100, 10));
      await until('the appended entries', () => documents(opened) === total('everything'));
      await until('the worker to have read to the end', () => opened.catalogue.progress('everything').unread.files === 0);
      const state = stateOf(opened, corpus) as { conversation: string[]; activity: string[] };
      assert.deepEqual(state.conversation, expected('everything').conversation);
      assert.deepEqual(state.activity, expected('everything').activity);

      const exit = await worker.stop();
      assert.deepEqual(exit, { code: 0, signal: null, diagnostics: '' });
      assert.equal(opened.catalogue.lease(), null, 'no lease is left behind');
    } finally {
      await worker.stop();
      index?.close();
    }
  });
});

test('a worker whose host is killed ends by itself and leaves no lease', async () => {
  await withScratch(async (scratch) => {
    const { corpus } = corpusOf(scratch);
    const root = join(scratch, 'index');
    const host = spawn(process.execPath, [fileURLToPath(new URL('./hosting-parent.ts', import.meta.url)), root, corpus.agentDirectory], { stdio: ['ignore', 'pipe', 'inherit'] });
    let printed = '';
    host.stdout.on('data', (piece: Buffer) => { printed += piece.toString(); });
    try {
      await until('the host to name its worker', () => printed.includes('\n'));
      const pid = Number(printed.trim());
      const index = openSessionIndex(root, repositoryRedaction());
      try {
        await until('the worker to hold the lease', () => index.catalogue.lease()?.pid === pid);
        host.kill('SIGKILL');
        await until('the worker to end', () => !alive(pid));
        assert.equal(index.catalogue.lease(), null);
      } finally {
        index.close();
      }
    } finally {
      host.kill('SIGKILL');
    }
  });
});

test('a worker that is sent a termination signal ends as one that is told to stop', async () => {
  await withScratch(async (scratch) => {
    const { corpus } = corpusOf(scratch);
    const root = join(scratch, 'index');
    const worker = startWorker({ root, agentDirectory: corpus.agentDirectory, setting: 'everything' });
    try {
      const index = openSessionIndex(root, repositoryRedaction());
      try {
        await until('the worker to hold the lease', () => index.catalogue.lease()?.pid === worker.pid);
        process.kill(worker.pid!, 'SIGTERM');
        assert.deepEqual(await worker.exited, { code: 0, signal: null, diagnostics: '' });
        assert.equal(index.catalogue.lease(), null);
      } finally {
        index.close();
      }
    } finally {
      await worker.stop();
    }
  });
});

test('a worker that fails ends with what it said, and the process that started it goes on', async () => {
  await withScratch(async (scratch) => {
    const { corpus } = corpusOf(scratch);
    const root = join(scratch, 'open-to-others');
    mkdirSync(root);
    chmodSync(root, 0o755);
    const exit = await startWorker({ root, agentDirectory: corpus.agentDirectory, setting: 'everything' }).exited;
    assert.equal(exit.code, 1);
    assert.match(exit.diagnostics, /RootNotPrivate/);
  });
});

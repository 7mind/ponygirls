// The catalogue's counts of text by kind against a count of the same files by other code.
import assert from 'node:assert/strict';
import { join } from 'node:path';
import test from 'node:test';
import { partDocuments } from '../src/engine.ts';
import { noText } from '../src/catalogue.ts';
import { repositoryRedaction } from '../src/redaction.ts';
import type { Origin } from '../src/setting.ts';
import { Corpus, MARKER, Random, WHOLE_FILE, assistant, countedParts, entries, header, holdingBench, text, thinking, toolCall, toolResult, user, withScratch, write, append } from './support.ts';

test('the text seen of every kind, in parts and bytes, also of the kinds that are not indexed', async () => {
  await withScratch(async (scratch) => {
    const corpus = new Corpus(scratch);
    const random = new Random(41);
    const wide = [
      user(900, `${MARKER} größer, 東京, 😀 and a password=zzredacted that is counted as it is indexed`),
      assistant(901, [thinking(`${MARKER} überlegt`), text(`${MARKER} réponse`), toolCall('bash', { command: `${MARKER} écho`, token: 'zzfield' })]),
      toolResult(902, `${MARKER} ${'ж'.repeat(3000)}`),
    ];
    const files: Array<{ path: string; origin: Origin }> = [
      { path: corpus.mainPath('--project--', 'one'), origin: 'main' },
      { path: corpus.mainPath('--other--', 'two'), origin: 'main' },
      { path: corpus.subagentPath('one', 'agent', 'three'), origin: 'subagent' },
      { path: corpus.subagentPath('one', 'agent', 'four'), origin: 'subagent' },
    ];
    for (const [at, file] of files.entries()) write(file.path, [header(`s${at}`, scratch), ...entries(random, 1, 30), ...wide]);
    const redaction = repositoryRedaction();
    const made = holdingBench({ root: join(scratch, 'index'), agentDirectory: corpus.agentDirectory, redaction });
    try {
      // Under the default the activity of the subagents' sessions is counted and not indexed.
      await made.pass('conversation-and-main-activity');
      for (const file of files) append(file.path, entries(random, 100, 15));
      await made.pass('conversation-and-main-activity');
      for (const origin of ['main', 'subagent'] as const) {
        const counted = noText();
        for (const file of files.filter((candidate) => candidate.origin === origin)) {
          for (const part of countedParts(file.path, redaction, WHOLE_FILE)) {
            counted[part.kind].parts += 1;
            counted[part.kind].bytes += Buffer.byteLength(part.text, 'utf8');
          }
        }
        assert.deepEqual(made.index.catalogue.textSeen(origin), counted);
        assert.ok(Object.values(counted).every((kind) => kind.parts > 0 && kind.bytes > kind.parts));
      }
      assert.equal(made.index.activity.words('überlegt', { kind: 'all' }, { limit: 10, offset: 0 }).total, 2, 'of the main sessions only');
      const documents = (origin: Origin, kinds: readonly ('user' | 'assistant' | 'summary' | 'thinking' | 'call' | 'result')[]): number => kinds.reduce((sum, kind) => sum + made.index.catalogue.textSeen(origin)[kind].parts, 0);
      assert.equal(partDocuments(made.index.conversation), documents('main', ['user', 'assistant', 'summary']) + documents('subagent', ['user', 'assistant', 'summary']));
      assert.equal(partDocuments(made.index.activity), documents('main', ['thinking', 'call', 'result']));
    } finally {
      made.close();
    }
  });
});

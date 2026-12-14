import { join } from 'node:path';
import { acquireSessionLock, JournalStore, LockHeld } from '../../src/store.ts';
import { MAX_BATCH_EVENTS } from '../../src/model.ts';
import { digest, evidenceFromEntry } from '../../src/evidence.ts';
const [mode, directory, owner] = process.argv.slice(2);
if (process.send === undefined) throw new Error('IPC required');
try {
  if (mode === 'lock') {
    const release = acquireSessionLock(directory, owner);
    process.on('message', () => { release(); process.disconnect(); });
    process.send({ ready: true });
  } else if (mode === 'attempt') {
    const journalDir = join(directory, 'historian', 'projects', digest(directory));
    const release = acquireSessionLock(journalDir, owner);
    const store = new JournalStore(join(journalDir, 'journal.sqlite'), directory);
    const evidence = evidenceFromEntry(owner, owner, { type: 'message', id: 'pending', parentId: null, timestamp: '2026-11-06T18:00:00Z', message: { role: 'user', content: 'Synthetic admitted work', timestamp: 1 } });
    store.capture(owner, true, [], [evidence], []);
    store.beginAttempt(store.batch(owner, MAX_BATCH_EVENTS), { provider: 'fixture', id: 'scripted', thinking: 'off' }, 'v1', digest('synthetic context'));
    process.on('message', () => { store.close(); release(); process.disconnect(); });
    process.send({ ready: true });
  } else if (mode === 'commit') {
    const store = new JournalStore(join(directory, 'journal.sqlite'), '/synthetic-project');
    const evidence = evidenceFromEntry(owner, owner, { type: 'message', id: 'entry', parentId: null, timestamp: '2026-11-06T13:00:00Z', message: { role: 'user', content: `Run ${owner}`, timestamp: 1 } });
    store.capture(owner, true, [], [evidence], []);
    process.on('message', () => {
      store.commit(store.batch(owner, MAX_BATCH_EVENTS), [{ episodeId: null, expectedRevision: 0, title: owner, kind: 'experiment', status: 'ongoing',
        claims: [{ section: 'objective', basis: 'reported', text: `Run ${owner}`, evidence: [evidence.ref] }] }],
      { provider: 'fixture', model: 'scripted', thinking: 'off', objective: 'v1', usage: null });
      store.publishMarkdown(); store.close(); process.send({ committed: true }, () => process.disconnect());
    });
    process.send({ ready: true });
  } else throw new Error('Unknown fixture mode');
} catch (error) {
  process.send({ error: error.message, held: error instanceof LockHeld }, () => { process.exitCode = 1; process.disconnect(); });
}

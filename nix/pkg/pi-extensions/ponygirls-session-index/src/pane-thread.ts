import { parentPort, workerData } from 'node:worker_threads';
import { SYSTEM_CLOCK } from './indexer.ts';
import { readMeaning } from './meaning-state.ts';
import { readPane, type ReadingAsked } from './pane-reading.ts';

// One reading of the index for a pane, in the thread of a process of its own, as a question is answered
// (`question-process.ts`). Loading this module reads what it was started with: nothing imports it.
if (parentPort === null) throw new Error('the pane\'s reading was not started as a thread');
parentPort.postMessage(await readPane(workerData as ReadingAsked, SYSTEM_CLOCK, readMeaning));

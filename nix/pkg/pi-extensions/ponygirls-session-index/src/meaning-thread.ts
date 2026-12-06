import { parentPort, workerData } from 'node:worker_threads';
import { readMeaning, type MeaningAsked } from './meaning-state.ts';

// One reading of the state of the search by meaning, in the thread of a process of its own, as a pane's reading of
// the index is made (`pane-thread.ts`): `inProcess` of `asking.ts` starts it. Loading this module reads what it
// was started with: nothing imports it.
if (parentPort === null) throw new Error('the reading of the search by meaning was not started as a thread');
parentPort.postMessage(await readMeaning(workerData as MeaningAsked));

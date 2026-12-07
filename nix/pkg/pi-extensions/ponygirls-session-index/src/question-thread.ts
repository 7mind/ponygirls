import { parentPort, workerData } from 'node:worker_threads';
import { answerAsked, type Asked } from './answering.ts';

// One question, in the thread of the question's process that does the work (`question-process.ts` says why there
// are both). Loading this module answers the question it was started with: nothing imports it.
if (parentPort === null) throw new Error('the question\'s module was not started as a thread');
parentPort.postMessage(await answerAsked(workerData as Asked));

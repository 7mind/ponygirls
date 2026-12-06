import { parentPort, workerData } from 'node:worker_threads';
import { answerAsked, type Asked } from './answering.ts';

// One question, in a thread of its own: nothing of the search runs in the thread that asked, which can end this
// one whatever it is doing. Loading this module answers the question it was started with: nothing imports it.
if (parentPort === null) throw new Error('the question\'s module was not started as a thread');
parentPort.postMessage(answerAsked(workerData as Asked));

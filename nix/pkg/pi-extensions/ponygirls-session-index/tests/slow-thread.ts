// A question's thread that stands still before it answers as the real one does: for the test of the bound.
import { parentPort, workerData } from 'node:worker_threads';
import { answerAsked, type Asked } from '../src/answering.ts';

const STANDS_STILL_MILLISECONDS = 3_000;
Atomics.wait(new Int32Array(new SharedArrayBuffer(4)), 0, 0, STANDS_STILL_MILLISECONDS);
parentPort!.postMessage(answerAsked(workerData as Asked));

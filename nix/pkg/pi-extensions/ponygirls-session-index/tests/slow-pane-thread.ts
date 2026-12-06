// A pane's reading that stands still before it reads as the real one does: for the test of the pane's bound.
import { parentPort, workerData } from 'node:worker_threads';
import { SYSTEM_CLOCK } from '../src/indexer.ts';
import { readIndex, type ReadingAsked } from '../src/pane-reading.ts';

const STANDS_STILL_MILLISECONDS = 3_000;
Atomics.wait(new Int32Array(new SharedArrayBuffer(4)), 0, 0, STANDS_STILL_MILLISECONDS);
parentPort!.postMessage(readIndex(workerData as ReadingAsked, SYSTEM_CLOCK));

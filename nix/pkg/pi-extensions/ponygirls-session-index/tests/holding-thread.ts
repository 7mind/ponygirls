// A question's thread that opens the index, begins to read it, and stands still inside that read, in a call that
// does not return: for the test that a question is ended while it holds the index.
import { writeFileSync } from 'node:fs';
import { workerData } from 'node:worker_threads';
import type { Asked } from '../src/answering.ts';
import { repositoryRedaction } from '../src/redaction.ts';
import { openSessionIndex } from '../src/session-index.ts';

const asked = workerData as Asked;
const index = openSessionIndex(asked.root, repositoryRedaction());
index.conversation.read(() => {
  index.conversation.counts();
  // The session of the question names the file that tells the test this process and that the read has begun.
  if (asked.question.kind === 'read') writeFileSync(asked.question.session, String(process.pid));
  Atomics.wait(new Int32Array(new SharedArrayBuffer(4)), 0, 0, 60_000);
});

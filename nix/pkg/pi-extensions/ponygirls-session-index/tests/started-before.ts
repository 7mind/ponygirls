// Loaded into a question's process before its own module, by a test: starts a process that does not return, as
// the question starts Git, and says who both are. The process is there before the question's process is given its
// question and with it its own bound, so a test of that bound does not depend on how long the question takes to
// get to Git.
import { spawn } from 'node:child_process';
import { writeFileSync } from 'node:fs';
import { isMainThread } from 'node:worker_threads';

// Once a process: a thread of it is given the same modules to load first.
if (isMainThread) {
  const told = process.env['SESSION_INDEX_TEST_STARTED'];
  if (told === undefined) throw new Error('no file to tell in');
  const started = spawn('sleep', ['600'], { stdio: 'ignore' });
  started.once('spawn', () => writeFileSync(told, `${process.pid} ${started.pid}`));
}

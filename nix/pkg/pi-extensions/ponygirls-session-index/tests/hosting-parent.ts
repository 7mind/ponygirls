// A process that hosts a worker as a session would, for the test that kills the host: it starts the worker,
// prints the worker's process id, and stays until it is killed.
import { startWorker } from '../src/worker-host.ts';

const [root, agentDirectory] = process.argv.slice(2);
if (root === undefined || agentDirectory === undefined) throw new Error('usage: hosting-parent.ts ROOT AGENT_DIRECTORY');
const worker = startWorker({ root, agentDirectory, setting: 'everything' });
process.stdout.write(`${worker.pid}\n`);
setInterval(() => {}, 1_000);

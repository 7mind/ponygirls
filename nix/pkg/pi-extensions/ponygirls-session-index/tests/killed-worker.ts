// A worker in a process of its own, for the tests that end one from outside: it takes the lease when it can, makes
// one pass and prints the steps it made and when it took the lease. With a step number as its last argument it kills itself, as `kill -9`
// would, when it has made that many steps.
import { Indexer, SYSTEM_CLOCK, type IndexerOptions, type Step } from '../src/indexer.ts';
import { openSessionIndex } from '../src/session-index.ts';
import { isSetting } from '../src/setting.ts';
import { NO_REDACTION, OWN_DIRECTORY, RUNNING, embeddingOf } from './support.ts';

const [root, agentDirectory, setting, optionsJson, dieAt] = process.argv.slice(2);
if (root === undefined || agentDirectory === undefined || !isSetting(setting) || optionsJson === undefined || dieAt === undefined) throw new Error('usage: killed-worker.ts ROOT AGENT_DIRECTORY SETTING OPTIONS_JSON STEP|never');
const options: Pick<IndexerOptions, 'times' | 'limits' | 'holder'> = JSON.parse(optionsJson);

const index = openSessionIndex(root, NO_REDACTION);
const steps: Step[] = [];
const indexer = new Indexer({
  catalogue: index.catalogue, conversation: index.conversation, activity: index.activity, redaction: NO_REDACTION, embedding: embeddingOf(index, root, {}), clock: SYSTEM_CLOCK, resolveProject: OWN_DIRECTORY,
  observe: (step) => {
    steps.push(step);
    if (String(steps.length) === dieAt) process.kill(process.pid, 'SIGKILL');
  },
  breathe: () => Promise.resolve(),
}, { ...options, agentDirectory, pid: process.pid });

const WAIT_FOR_LEASE_MILLISECONDS = 20_000;
const started = Date.now();
while (!indexer.acquire()) {
  if (Date.now() - started > WAIT_FOR_LEASE_MILLISECONDS) throw new Error('the lease did not come free');
  await new Promise((resolve) => { setTimeout(resolve, options.times.leaseExpiry); });
}
const acquired = index.catalogue.lease()?.acquired;
await indexer.pass(setting, RUNNING);
indexer.release();
index.close();
process.stdout.write(JSON.stringify({ steps, acquired }));

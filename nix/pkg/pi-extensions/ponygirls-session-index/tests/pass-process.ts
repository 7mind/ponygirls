// One pass of a real worker over an index, as a process of its own: it takes the lease, reads what the session
// files have that the index lacks, commits, gives the lease back and ends. For tests that need a worker's batch
// committed at a chosen moment of a question, which is synchronous and cannot wait for a pass of its own thread.
import { repositoryRedaction } from '../src/redaction.ts';
import { isSetting } from '../src/setting.ts';
import { NO_REDACTION, holdingBench } from './support.ts';

const [root, agentDirectory, setting, redaction] = process.argv.slice(2);
if (root === undefined || agentDirectory === undefined || !isSetting(setting)) throw new Error('usage: pass-process.ts ROOT AGENT_DIRECTORY SETTING [repository]');
const worker = holdingBench({ root, agentDirectory, redaction: redaction === 'repository' ? repositoryRedaction() : NO_REDACTION });
const result = await worker.pass(setting);
worker.indexer.release();
worker.close();
if (!result.complete) throw new Error('the pass did not end');

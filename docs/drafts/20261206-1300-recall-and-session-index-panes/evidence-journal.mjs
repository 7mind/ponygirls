// For the evidence of the pane /recall only: writes one episode into the Historian's journal of a fixture project, as
// another session of the project would, with the fixture of the Historian's own tests.
// usage (in a directory that holds ponygirls-historian and ponygirls-inbox beside node_modules): node evidence-journal.mjs AGENT_DIR CWD
import { journalDirectory, journalIn } from './ponygirls-historian/tests/recall-fixtures.mjs';
import { resolveProject } from './ponygirls-inbox/src/project.ts';

const [agentDir, cwd] = process.argv.slice(2);
const closing = [];
const journal = journalIn({ after: close => closing.push(close) }, journalDirectory(agentDir, cwd), resolveProject(cwd));
journal.begin('an-earlier-session', 'Gateway restart', ['The KESTREL gateway was restarted at noon', 'The restart cleared the queue of pending jobs']);
for (const close of closing) await close();

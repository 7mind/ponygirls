/**
 * Checks the committed questions against the fixture: the documents of the archive, the journal's episodes and
 * the content of the three services. Exits with 1 on a fault.
 *
 *   node check-content.mjs
 */
import { Places, sessionDocuments } from '../recall-canary/documents.mjs';
import { ARTIFACTS, OTHER_ARTIFACTS, OTHER_RECORDS, OTHER_SESSIONS, RECORDS, SESSIONS } from './content.mjs';
import { committedQuestions, questionFaults } from './questions.mjs';

const documents = sessionDocuments();
const faults = questionFaults(new Places(documents));
for (const fault of faults) console.log(fault);
console.log(`${documents.archived.length} archived documents, ${documents.recent.length} recent; ${RECORDS.length}+${OTHER_RECORDS.length} records, ${SESSIONS.length}+${OTHER_SESSIONS.length} sessions, ${ARTIFACTS.length}+${OTHER_ARTIFACTS.length} artifacts; ${committedQuestions().length} questions, ${faults.length} faults`);
process.exitCode = faults.length === 0 ? 0 : 1;

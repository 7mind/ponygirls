/**
 * Checks the committed questions against the fixture: the documents of the archive and the journal's episodes.
 * Exits with 1 on a fault.
 *
 *   node check-fixture.mjs
 */
import { Places, sessionDocuments } from './documents.mjs';
import { committedQuestions, questionFaults } from './questions.mjs';

const documents = sessionDocuments();
const faults = questionFaults(new Places(documents));
for (const fault of faults) console.log(fault);
const bytes = documents.archived.reduce((total, document) => total + document.bytes, 0);
console.log(`${documents.archived.length} archived documents (${bytes} bytes), ${documents.recent.length} recent; ${committedQuestions().length} questions, ${faults.length} faults`);
process.exitCode = faults.length === 0 ? 0 : 1;

/**
 * Checks the committed questions against the fixture with the added records. Exits with 1 on a fault.
 *
 *   node check-content.mjs
 */
import { Places, sessionDocuments } from '../recall-canary/documents.mjs';
import { EXTRA_RECORDS } from './content.mjs';
import { failedQuestions, questionFaults, regressionQuestions } from './questions.mjs';

const faults = questionFaults(new Places(sessionDocuments()));
for (const fault of faults) console.log(fault);
console.log(`${EXTRA_RECORDS.length} added records; ${failedQuestions().length} questions of class F, ${regressionQuestions().length} of the regression; ${faults.length} faults`);
process.exitCode = faults.length === 0 ? 0 : 1;

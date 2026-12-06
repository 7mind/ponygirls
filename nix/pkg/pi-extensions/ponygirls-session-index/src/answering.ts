import { answer } from './asked.ts';
import type { Answer, Question } from './question.ts';
import { repositoryRedaction } from './redaction.ts';
import { openSessionIndex } from './session-index.ts';

/** What the asking thread hands over. `checkUntil`: when the question stops what it can leave undone, by the wall
 *  clock. */
export interface Asked { readonly root: string; readonly question: Question; readonly checkUntil: number }

export function answerAsked(asked: Asked): Answer {
  const redaction = repositoryRedaction();
  const index = openSessionIndex(asked.root, redaction);
  try {
    return answer({ index, redaction, ownFile: asked.question.ownFile }, asked.question, { over: () => Date.now() >= asked.checkUntil });
  } finally {
    index.close();
  }
}

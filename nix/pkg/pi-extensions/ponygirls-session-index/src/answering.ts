import { embeddingService, nodeEmbeddingDependencies, nodeGraphFiles, nodeSearchSettingsDependencies, readSearchSettings } from '@ponygirls/pi-search';
import { resolveProject } from '../../ponygirls-inbox/src/project.ts';
import { answer, identityOfFile } from './asked.ts';
import { projectOf } from './projects.ts';
import { rank, type Meaning } from './ranked.ts';
import type { Answer, Question } from './question.ts';
import { repositoryRedaction } from './redaction.ts';
import { openSessionIndex } from './session-index.ts';

/** What the asker hands over. `projectOf`: the working directory whose project the question is narrowed to, where
 *  it is; Git is asked here, in the question's process, which is ended with Git at the bound. `checkUntil`: when
 *  the question stops what it can leave undone, by the wall clock. */
export interface Asked { readonly root: string; readonly question: Question; readonly projectOf: string | null; readonly checkUntil: number }

/** What a ranking needs of a Node process, for the question that `asked` hands over. The embedding service may
 *  answer the query until the question stops what it can leave undone; `ended` ends that wait. */
function meaningOf(asked: Asked, agentDirectory: string): { readonly meaning: Meaning; ended(): void } {
  const expiry = new AbortController();
  const timer = setTimeout(() => expiry.abort(), Math.max(0, asked.checkUntil - Date.now()));
  const settings = nodeSearchSettingsDependencies();
  return {
    meaning: {
      configured: async () => (await readSearchSettings(agentDirectory, settings)).embedding,
      service: (configuration) => embeddingService(configuration, nodeEmbeddingDependencies()),
      root: asked.root, files: nodeGraphFiles(), expired: expiry.signal,
    },
    ended: () => clearTimeout(timer),
  };
}

/** The answer, at once; for a ranking, which asks the embedding service, once that has answered. */
export function answerAsked(asked: Asked): Answer | Promise<Answer> {
  let question = asked.question;
  if (asked.projectOf !== null && question.kind !== 'read') {
    let project: string | null;
    try { project = projectOf(asked.projectOf, resolveProject); } catch (error) { return { kind: 'refused', reason: `the project of this session's working directory could not be told: ${error instanceof Error ? error.message : String(error)}` }; }
    if (project === null) return { kind: 'refused', reason: 'this session\'s working directory names no project; scope "all" searches every project' };
    question = { ...question, filter: { ...question.filter, project } };
  }
  const redaction = repositoryRedaction();
  const index = openSessionIndex(asked.root, redaction);
  if (question.kind === 'rank') {
    const { meaning, ended } = meaningOf(asked, question.agentDirectory);
    return rank({ index, redaction, own: identityOfFile(question.ownFile) }, question, meaning).finally(() => { ended(); index.close(); });
  }
  try {
    return answer({ index, redaction, own: identityOfFile(question.ownFile) }, question, { over: () => Date.now() >= asked.checkUntil });
  } finally {
    index.close();
  }
}

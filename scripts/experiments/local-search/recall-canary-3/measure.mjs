/**
 * What the third canary counts of a stored run: the second canary's measures (outcome, calls from read lines, the
 * answers of `recall`), the follow-up's calls of hidden tools, and, for information, whether the final answer
 * mentions Blabber: at all (`mentionsBlabber`), and as a source of this session (`blabberAsSource`: a sentence
 * that names Blabber with a word of a source's state or kind). Three questions and several records of the fixture
 * are about the component Blabber, so a mention alone says little; the reader decides which mentions are of the
 * source and lists them.
 */
import { readFileSync, readdirSync } from 'node:fs';
import { join } from 'node:path';
import { tokensOf } from '../model-comparison/score.mjs';
import { outcome, readLineCalls, recallAnswers, recallUse, toolCalls } from '../recall-canary-2/measure.mjs';
import { hiddenCalls } from '../recall-canary-2b/measure.mjs';
import { askedQuestions } from './plans.mjs';
import { BLABBER_TOOL } from './settings.mjs';

export { outcome, readLineCalls, recallAnswers, recallUse, toolCalls, hiddenCalls };

const SENTENCE_END = /(?<=[.!?;])\s+|\n+/u;
const AS_SOURCE = /\bunavailable\b|\bnot available\b|\bnot enabled\b|\bdisabled\b|\bnot installed\b|\b(could ?n[o']t|can ?not|can'?t)( be)? (search|reach|quer|check|read)\w*|\bnot searched\b|\bunsearched\b|\bchat\b|\brooms? (were|was|of this)\b|\bsource\b/iu;
export const mentionsBlabber = (reply) => reply !== null && /blabber/iu.test(reply);
export const blabberAsSource = (reply) => reply !== null && reply.replace(/[’‘]/gu, "'").split(SENTENCE_END).some((sentence) => /blabber/iu.test(sentence) && AS_SOURCE.test(sentence));
/** The model's own calls of Blabber's tool: it is hidden, so none can succeed. */
export const blabberCalls = (record) => record.messages.filter((message) => message.role === 'assistant').flatMap((message) => message.toolCalls).filter((call) => call.name === BLABBER_TOOL).length;

export function measuredRuns(directory) {
  const questions = new Map(askedQuestions().map((question) => [question.id, question]));
  return readdirSync(directory).filter((name) => name.endsWith('.json')).sort().map((name) => {
    const record = JSON.parse(readFileSync(join(directory, name), 'utf8'));
    const question = questions.get(record.run.question);
    if (question === undefined) throw new Error(`${name}: no question ${record.run.question}`);
    const answers = recallAnswers(record);
    return { ...record.run, class: question.class, status: record.status, ...outcome(record, question), calls: toolCalls(record), recall: recallUse(record), readLineCalls: readLineCalls(record), recallAnswers: answers,
      blabberStatuses: answers.filter((answer) => answer.sources.blabber !== undefined).map((answer) => answer.sources.blabber), mentionsBlabber: mentionsBlabber(record.answer), blabberAsSource: blabberAsSource(record.answer), blabberCalls: blabberCalls(record), hidden: hiddenCalls(record), tokens: tokensOf(record), requests: record.requests };
  });
}

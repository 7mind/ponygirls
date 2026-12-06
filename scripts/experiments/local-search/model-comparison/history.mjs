/**
 * The seeded history of a subject session: a request to survey the repository, one bash call and its result for
 * each document of the sample, and the closing reply. The texts here are the fixture's and are the same in every
 * arm; none of them names a question, a target or an answer.
 */

export const SURVEY_REQUEST = 'Survey this repository for me before I ask questions about it: read its documents and sources, look at its Git history, search it and list its files as you see fit. Do not summarise; I will ask afterwards.';
export const CLOSING_REPLY = 'I have run the survey: documents and source files read, Git history and diffs shown, searches and listings made. Ask me what you want to know.';
/** The summary that history C holds in place of everything before it, in the form of Pi's own compaction summaries. */
export const COMPACTION_SUMMARY = [
  '## Goal',
  'The user asked for a survey of this repository (documents, sources, Git history, searches, listings) and will ask questions about what the commands printed.',
  '',
  '## Progress',
  '- The survey is done: several hundred shell commands ran (`cat` and `sed -n` of documents and source files, `git log`, `git show`, `git diff`, `rg` searches, file listings).',
  '- Their output is no longer in context. The context archive holds it; the tool `context_recall` lists, searches and reads it.',
  '',
  '## Next',
  'Answer the user\'s questions from the archived output.',
].join('\n');

const FIXTURE_MODEL = { api: 'openai-completions', provider: 'fixture', model: 'fixture' };
const NO_USAGE = { input: 0, output: 0, cacheRead: 0, cacheWrite: 0, totalTokens: 0, cost: { input: 0, output: 0, cacheRead: 0, cacheWrite: 0, total: 0 } };
/** The seeded messages carry times a second apart from this one, so that two preparations write the same entries. */
const FIRST_TIMESTAMP = Date.UTC(2026, 11, 5, 12, 0, 0);
const STEP_MS = 1000;

const assistant = (content, timestamp) => ({ role: 'assistant', content, ...FIXTURE_MODEL, usage: NO_USAGE, stopReason: content.some((part) => part.type === 'toolCall') ? 'toolUse' : 'stop', timestamp });

/**
 * Appends the survey to an empty session: the request, then for each document its command as a bash call and its
 * text as the result. Returns the ids of the result entries, by the document's key.
 */
export function appendSurvey(manager, documents) {
  let timestamp = FIRST_TIMESTAMP;
  const next = () => { timestamp += STEP_MS; return timestamp; };
  manager.appendMessage({ role: 'user', content: SURVEY_REQUEST, timestamp: next() });
  const results = new Map();
  documents.forEach((document, number) => {
    const toolCallId = `call_${String(number + 1).padStart(4, '0')}`;
    manager.appendMessage(assistant([{ type: 'toolCall', id: toolCallId, name: 'bash', arguments: { command: document.command } }], next()));
    results.set(document.key, manager.appendMessage({ role: 'toolResult', toolCallId, toolName: 'bash', content: [{ type: 'text', text: document.text }], isError: false, timestamp: next() }));
  });
  return { results, closingTimestamp: next() };
}

export const closingReply = (timestamp) => assistant([{ type: 'text', text: CLOSING_REPLY }], timestamp);

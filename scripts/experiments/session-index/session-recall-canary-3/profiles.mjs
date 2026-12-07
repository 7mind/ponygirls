/** The baseline of what a subject is sent in an arm (profiles.json, from the dry requests), and the check of a run's first request against it. */
import { existsSync, readFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { toolsOf } from '../session-recall-canary/profiles.mjs';
import { ARMS, DECLARED, SUBJECTS, TOOL } from './settings.mjs';

export const PROFILES_FILE = join(dirname(fileURLToPath(import.meta.url)), 'profiles.json');
export const cellKey = (run) => `${run.subject}/${run.arm}`;
const toolOf = (record, name) => record.profile.tools.find((tool) => tool.name === name);
/** Whether the declaration of a tool names the mode `hybrid` (a profile holds the parameters as a JSON text). */
export const namesHybrid = (record, name) => JSON.stringify(toolOf(record, name)).includes('hybrid');
export const cellOf = (record) => ({ systemSha256: record.profile.systemSha256, toolsSha256: record.profile.toolsSha256, historySha256: record.profile.historySha256, extensions: record.run.extensions, toolNames: record.profile.toolNames,
  sessionRecallNamesHybrid: namesHybrid(record, TOOL), sessionRecallDescription: toolOf(record, TOOL).description, sessionRecallParameters: toolOf(record, TOOL).parameters, recallParameters: toolOf(record, 'recall').parameters });
export function profileFaults(record, baseline) {
  const { run, profile } = record;
  if (profile === null) return ['no request was built'];
  const subject = SUBJECTS.find((candidate) => candidate.id === run.subject);
  const faults = [];
  const expect = (name, actual, expected) => { if (actual !== expected) faults.push(`${name} is ${JSON.stringify(actual)}, expected ${JSON.stringify(expected)}`); };
  expect('the model of the request', profile.requestModel, subject.model);
  expect('the effort of the request', profile.effort, subject.thinking);
  // Pi's reserved placeholder is in a request of some providers and is no tool (the first canary's profiles.mjs).
  expect('the declared tools', toolsOf(profile).join(','), DECLARED.join(','));
  expect('whether session_recall names the mode hybrid', namesHybrid(record, TOOL), ARMS[run.arm].bundle === 'b');
  expect('whether the last item of the conversation is the prompt', profile.lastIsPrompt, true);
  expect('the mentions of the run\'s own directories', profile.scratchMentions, 0);
  expect('the places where the record holds a value of the search settings', record.settingsMentions, 0);
  expect('whether the embedding was complete before the prompt', record.readiness !== null && record.readiness.embedding !== undefined ? record.readiness.embedding.complete : false, ARMS[run.arm].embedding);
  if (baseline !== null) {
    const cell = baseline.cells[cellKey(run)];
    expect('the system prompt', profile.systemSha256, cell.systemSha256);
    expect('the tool definitions', profile.toolsSha256, cell.toolsSha256);
    expect('the bundle of extensions', run.extensions, cell.extensions);
  }
  return faults;
}
export const committedBaseline = () => existsSync(PROFILES_FILE) ? JSON.parse(readFileSync(PROFILES_FILE, 'utf8')) : null;

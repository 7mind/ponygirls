/** The baseline of what a subject is sent (profiles.json, from the dry requests), and the check of a run's first request against it. */
import { existsSync, readFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { RECALL_TOOL, SUBJECTS, declaredTools } from './settings.mjs';

export const PROFILES_FILE = join(dirname(fileURLToPath(import.meta.url)), 'profiles.json');
/** What the baseline keeps of a subject's first request, with the description of `recall` that it is sent. */
export const cellOf = (record) => ({ systemSha256: record.profile.systemSha256, toolsSha256: record.profile.toolsSha256, historySha256: record.profile.historySha256, extensions: record.run.extensions, toolNames: record.profile.toolNames,
  recallDescription: record.profile.tools.find((tool) => tool.name === RECALL_TOOL).description, recallParameters: record.profile.tools.find((tool) => tool.name === RECALL_TOOL).parameters });

export function profileFaults(record, baseline) {
  const { run, profile } = record;
  if (profile === null) return ['no request was built'];
  const subject = SUBJECTS.find((candidate) => candidate.id === run.subject);
  const faults = [];
  const expect = (name, actual, expected) => { if (actual !== expected) faults.push(`${name} is ${JSON.stringify(actual)}, expected ${JSON.stringify(expected)}`); };
  expect('the model of the request', profile.requestModel, subject.model);
  expect('the effort of the request', profile.effort, subject.thinking);
  expect('the declared tools', profile.toolNames.join(','), declaredTools().join(','));
  expect('whether the last item of the conversation is the prompt', profile.lastIsPrompt, true);
  expect('the mentions of the run\'s own directories', profile.scratchMentions, 0);
  expect('the mentions of the servers\' tokens, addresses and directories', profile.secretMentions, 0);
  expect('the mentions of the working directory', profile.workMentions, 1);
  expect('the tool of Blabber', record.readiness === null ? null : record.readiness.blabber, 'hidden');
  if (baseline !== null) {
    const cell = baseline.cells[run.subject];
    expect('the system prompt', profile.systemSha256, cell.systemSha256);
    expect('the tool definitions', profile.toolsSha256, cell.toolsSha256);
    expect('the seeded history', profile.historySha256, cell.historySha256);
    expect('the bundle of extensions', run.extensions, cell.extensions);
  }
  return faults;
}
export const committedBaseline = () => existsSync(PROFILES_FILE) ? JSON.parse(readFileSync(PROFILES_FILE, 'utf8')) : null;

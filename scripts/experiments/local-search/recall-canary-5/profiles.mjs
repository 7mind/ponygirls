/** The baseline of what a subject is sent in an arm (profiles.json, from the dry requests), and the check of a run's first request against it. */
import { existsSync, readFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { SUBJECTS, declaredTools } from './settings.mjs';

export const PROFILES_FILE = join(dirname(fileURLToPath(import.meta.url)), 'profiles.json');
/** The sentence that the unit adds to the description of `recall`. */
export const NEW_SENTENCE = 'Where that tool is not among your tools, give its name and arguments to recall as "read", without a query: recall calls it and returns what it returns.';
export const cellKey = (run) => `${run.subject}/${run.arm}`;
const recallOf = (record) => record.profile.tools.find((tool) => tool.name === 'recall');
/** Whether the tool `recall` of a request has the parameter `read`; a profile holds the parameters as a JSON text. */
export const hasRead = (record) => { const { parameters } = recallOf(record); return (typeof parameters === 'string' ? parameters : JSON.stringify(parameters)).includes('"read"'); };
export function cellOf(record) {
  const recall = recallOf(record);
  return { systemSha256: record.profile.systemSha256, toolsSha256: record.profile.toolsSha256, historySha256: record.profile.historySha256, extensions: record.run.extensions, toolNames: record.profile.toolNames, recallDescription: recall.description, recallParameters: recall.parameters };
}
/** `excerpt` runs have a prompt of their own and are held against the declared tools only. */
export function profileFaults(record, baseline) {
  const { run, profile } = record;
  if (profile === null) return ['no request was built'];
  const subject = SUBJECTS.find((candidate) => candidate.id === run.subject);
  const faults = [];
  const expect = (name, actual, expected) => { if (actual !== expected) faults.push(`${name} is ${JSON.stringify(actual)}, expected ${JSON.stringify(expected)}`); };
  const recall = recallOf(record);
  expect('the model of the request', profile.requestModel, subject.model);
  expect('the effort of the request', profile.effort, subject.thinking);
  expect('the declared tools', profile.toolNames.join(','), declaredTools().join(','));
  expect('whether the last item of the conversation is the prompt', profile.lastIsPrompt, true);
  expect('the mentions of the run\'s own directories', profile.scratchMentions, 0);
  expect('the mentions of the servers\' tokens, addresses and directories', profile.secretMentions, 0);
  expect('the tool of the session index', record.readiness === null ? null : record.readiness.sessionTool, 'direct');
  expect('whether the description of recall holds the new sentence', recall.description.includes(NEW_SENTENCE), run.arm === 'B');
  expect('whether recall has the parameter read', hasRead(record), run.arm === 'B');
  expect('whether a tool of Chronicle or Manure is declared', profile.toolNames.some((name) => /^mcp__(chronicle|manure)__/u.test(name)), false);
  if (baseline !== null) {
    const cell = baseline.cells[cellKey(run)];
    expect('the system prompt', profile.systemSha256, cell.systemSha256);
    expect('the tool definitions', profile.toolsSha256, cell.toolsSha256);
    expect('the seeded history', profile.historySha256, cell.historySha256);
    expect('the bundle of extensions', run.extensions, cell.extensions);
  }
  return faults;
}
export const committedBaseline = () => existsSync(PROFILES_FILE) ? JSON.parse(readFileSync(PROFILES_FILE, 'utf8')) : null;

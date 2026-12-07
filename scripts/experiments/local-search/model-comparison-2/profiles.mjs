/** The baseline of what a subject is sent in an arm (profiles.json, from the dry requests), and the check of a run's first request against it. */
import { existsSync, readFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { ARMS, BLABBER_TOOL, RECALL, SUBJECTS, declaredTools } from './settings.mjs';

export const PROFILES_FILE = join(dirname(fileURLToPath(import.meta.url)), 'profiles.json');
export const cellKey = (run) => `${run.subject}/${run.arm}`;
const sizeOf = (tool) => Buffer.byteLength(JSON.stringify(tool));
export function cellOf(record) {
  const recall = record.profile.tools.find((tool) => tool.name === RECALL);
  return { systemSha256: record.profile.systemSha256, toolsSha256: record.profile.toolsSha256, historySha256: record.profile.historySha256, extensions: record.run.extensions, toolNames: record.profile.toolNames, systemBytes: Buffer.byteLength(record.profile.system ?? ''),
    toolBytes: Object.fromEntries(record.profile.tools.map((tool) => [tool.name, sizeOf(tool)])), recallBytes: recall === undefined ? 0 : sizeOf(recall) };
}
export function profileFaults(record, baseline) {
  const { run, profile } = record;
  if (profile === null) return ['no request was built'];
  const subject = SUBJECTS.find((candidate) => candidate.id === run.subject);
  const faults = [];
  const expect = (name, actual, expected) => { if (actual !== expected) faults.push(`${name} is ${JSON.stringify(actual)}, expected ${JSON.stringify(expected)}`); };
  expect('the model of the request', profile.requestModel, subject.model);
  expect('the effort of the request', profile.effort, subject.thinking);
  expect('the declared tools', profile.toolNames.join(','), declaredTools(run.arm).join(','));
  expect('whether recall is declared', profile.toolNames.includes(RECALL), ARMS[run.arm].recall);
  expect('whether Blabber\'s tool is declared', profile.toolNames.includes(BLABBER_TOOL), true);
  expect('whether the last item of the conversation is the prompt', profile.lastIsPrompt, true);
  expect('the mentions of the run\'s own directories', profile.scratchMentions, 0);
  expect('the mentions of the servers\' tokens, addresses and directories', profile.secretMentions, 0);
  expect('the tool of the session index', record.readiness === null ? null : record.readiness.sessionTool, 'direct');
  if (baseline !== null) {
    const cell = baseline.cells[cellKey(run)];
    expect('the system prompt', profile.systemSha256, cell.systemSha256);
    expect('the tool definitions', profile.toolsSha256, cell.toolsSha256);
    expect('the seeded history', profile.historySha256, cell.historySha256);
    expect('the bundle of extensions', run.extensions, cell.extensions);
  }
  return faults;
}
/** What differs between the arms of a subject in the first request: nothing but the tool `recall`, or what is listed. */
export function armDifferences(baseline, subject) {
  const a = baseline.cells[`${subject}/A`], b = baseline.cells[`${subject}/B`];
  const differences = [];
  if (a.systemSha256 !== b.systemSha256) differences.push(`the system prompt (${a.systemBytes} and ${b.systemBytes} bytes)`);
  if (a.historySha256 !== b.historySha256) differences.push('the seeded history');
  if (a.extensions !== b.extensions) differences.push('the bundle');
  for (const name of new Set([...Object.keys(a.toolBytes), ...Object.keys(b.toolBytes)])) if (name !== RECALL && a.toolBytes[name] !== b.toolBytes[name]) differences.push(`the tool ${name}`);
  if (b.toolNames.filter((name) => !a.toolNames.includes(name)).join(',') !== RECALL || a.toolNames.some((name) => !b.toolNames.includes(name))) differences.push('the declared tools beyond recall');
  return differences;
}
export const committedBaseline = () => existsSync(PROFILES_FILE) ? JSON.parse(readFileSync(PROFILES_FILE, 'utf8')) : null;

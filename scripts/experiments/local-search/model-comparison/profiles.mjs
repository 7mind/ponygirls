/**
 * What a subject is sent, checked from the request itself. `verify-dry.mjs` builds the first request of every cell
 * and stops it unsent; this module reduces those requests to the committed baseline (profiles.json) and compares
 * the first request of every later run with it.
 */
import { readFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { ARMS, HISTORIES, SUBJECTS } from './settings.mjs';

export const PROFILES_FILE = join(dirname(fileURLToPath(import.meta.url)), 'profiles.json');
const RECALL_TOOL = 'context_recall';
/** What the tool's description holds only while the hybrid switch is on. */
const HYBRID_MARK = 'mode=hybrid';

/** Why the profile of a run's first request is not what the protocol registers for its cell, as a list; empty where it is. */
export function profileFaults(record, baseline) {
  const { run, profile } = record;
  if (profile === null) return ['no request was built'];
  const subject = SUBJECTS.find((candidate) => candidate.id === run.subject);
  const faults = [];
  const expect = (name, actual, expected) => { if (actual !== expected) faults.push(`${name} is ${JSON.stringify(actual)}, expected ${JSON.stringify(expected)}`); };
  expect('the model of the request', profile.requestModel, subject.model);
  expect('the effort of the request', profile.effort, subject.thinking);
  expect('the declared tools', profile.toolNames.join(','), RECALL_TOOL);
  expect('whether the description names the hybrid mode', profile.recallDescription !== null && profile.recallDescription.includes(HYBRID_MARK), run.arm === 'B');
  expect('whether the last item of the conversation is the prompt', profile.lastIsPrompt, true);
  expect('the mentions of the run\'s directories', profile.scratchMentions, 1);
  expect('the mentions of the working directory in the system prompt', profile.workMentionsInSystem, 1);
  if (baseline !== null) {
    expect('the system prompt', profile.systemSha256, baseline.systemSha256);
    expect('the tool definitions', profile.toolsSha256, baseline.tools[run.subject][run.arm].sha256);
    expect('the seeded history', profile.historySha256, baseline.history[run.subject][run.history]);
  }
  return faults;
}

/** The baseline of the dry requests: one system prompt for all, the tool definitions by subject and arm, the history by subject and history. */
export function baselineOf(records) {
  const of = (subject, arm, history) => {
    const found = records.find((record) => record.run.subject === subject && record.run.arm === arm && record.run.history === history);
    if (found === undefined || found.profile === null) throw new Error(`no dry request for ${subject} ${arm} ${history}`);
    return found.profile;
  };
  const systems = new Set(records.map((record) => record.profile.systemSha256));
  if (systems.size !== 1) throw new Error(`the system prompt differs between cells: ${[...systems].join(', ')}`);
  const baseline = { systemSha256: [...systems][0], system: records[0].profile.system, tools: {}, history: {} };
  for (const { id } of SUBJECTS) {
    baseline.tools[id] = {};
    baseline.history[id] = {};
    for (const arm of ARMS) {
      const [first, second] = HISTORIES.map((history) => of(id, arm, history));
      if (first.toolsSha256 !== second.toolsSha256) throw new Error(`${id} ${arm}: the tool definitions differ between the histories`);
      baseline.tools[id][arm] = { sha256: first.toolsSha256, description: first.recallDescription, parameters: first.recallParameters };
    }
    for (const history of HISTORIES) {
      const [first, second] = ARMS.map((arm) => of(id, arm, history));
      if (first.historySha256 !== second.historySha256) throw new Error(`${id} ${history}: the seeded history differs between the arms`);
      baseline.history[id][history] = first.historySha256;
    }
    if (baseline.tools[id].A.sha256 === baseline.tools[id].B.sha256) throw new Error(`${id}: the arms declare the same tool`);
  }
  return baseline;
}

export const committedBaseline = () => JSON.parse(readFileSync(PROFILES_FILE, 'utf8'));

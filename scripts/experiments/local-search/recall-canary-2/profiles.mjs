/**
 * What a subject is sent, checked from the request itself, as in the first canary (../recall-canary/profiles.mjs):
 * `verify-dry.mjs` builds the first request of every subject and arm and stops it unsent; this module reduces those
 * requests to the committed baseline (profiles.json) and compares the first request of every later run with it. A
 * run of class F has the first request of arm B: its session connected before the Haystack server was stopped.
 */
import { readFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { ARMS, SUBJECTS, toolsOf } from './settings.mjs';

export const PROFILES_FILE = join(dirname(fileURLToPath(import.meta.url)), 'profiles.json');

/** Why the profile of a run's first request is not what the protocol registers for its cell, as a list; empty where it is. */
export function profileFaults(record, baseline) {
  const { run, profile } = record;
  if (profile === null) return ['no request was built'];
  const subject = SUBJECTS.find((candidate) => candidate.id === run.subject);
  const faults = [];
  const expect = (name, actual, expected) => { if (actual !== expected) faults.push(`${name} is ${JSON.stringify(actual)}, expected ${JSON.stringify(expected)}`); };
  expect('the model of the request', profile.requestModel, subject.model);
  expect('the effort of the request', profile.effort, subject.thinking);
  expect('the declared tools', profile.toolNames.join(','), toolsOf(run.arm).join(','));
  expect('whether the last item of the conversation is the prompt', profile.lastIsPrompt, true);
  expect('the mentions of the run\'s own directories', profile.scratchMentions, 0);
  expect('the mentions of the servers\' tokens, addresses and directories', profile.secretMentions, 0);
  expect('the mentions of the working directory', profile.workMentions, 1);
  expect('the mentions of the working directory in the system prompt', profile.workMentionsInSystem, 1);
  if (baseline !== null) {
    expect('the system prompt', profile.systemSha256, baseline.systemSha256);
    expect('the tool definitions', profile.toolsSha256, baseline.tools[run.subject][run.arm].sha256);
    expect('the seeded history', profile.historySha256, baseline.history[run.subject]);
  }
  return faults;
}

/** The baseline of the dry requests: one system prompt for all, the tool definitions by subject and arm, the history by subject. */
export function baselineOf(records) {
  const systems = new Set(records.map((record) => record.profile.systemSha256));
  if (systems.size !== 1) throw new Error(`the system prompt differs between cells: ${[...systems].join(', ')}`);
  const baseline = { systemSha256: [...systems][0], system: records[0].profile.system, tools: {}, history: {} };
  for (const { id } of SUBJECTS) {
    baseline.tools[id] = {};
    const ofSubject = records.filter((record) => record.run.subject === id);
    const histories = new Set(ofSubject.map((record) => record.profile.historySha256));
    if (histories.size !== 1) throw new Error(`${id}: the seeded history differs between the arms`);
    baseline.history[id] = [...histories][0];
    for (const arm of ARMS) {
      const found = ofSubject.find((record) => record.run.arm === arm);
      if (found === undefined) throw new Error(`no dry request for ${id} ${arm}`);
      baseline.tools[id][arm] = { sha256: found.profile.toolsSha256, tools: found.profile.tools };
    }
  }
  return baseline;
}

export const committedBaseline = () => JSON.parse(readFileSync(PROFILES_FILE, 'utf8'));

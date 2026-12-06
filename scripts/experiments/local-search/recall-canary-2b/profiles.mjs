/**
 * What a subject is sent, checked from the request itself, as in the second canary: `verify-dry.mjs` builds the first
 * request of a cell (a subject, a condition, the Haystack server present or absent at the start) and stops it
 * unsent; profiles.json holds the baseline of every cell, and the first request of every later run is compared with
 * its cell's. A held run has the first request of its condition with the server present.
 */
import { existsSync, readFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { SUBJECTS, cellOf, toolsOf } from './settings.mjs';

export const PROFILES_FILE = join(dirname(fileURLToPath(import.meta.url)), 'profiles.json');
export const cellKey = (run) => `${run.subject}/${cellOf(run.condition, run.haystack)}`;

/** Why the profile of a run's first request is not what the protocol registers for its cell, as a list; empty where it is. */
export function profileFaults(record, baseline) {
  const { run, profile } = record;
  if (profile === null) return ['no request was built'];
  const subject = SUBJECTS.find((candidate) => candidate.id === run.subject);
  const faults = [];
  const expect = (name, actual, expected) => { if (actual !== expected) faults.push(`${name} is ${JSON.stringify(actual)}, expected ${JSON.stringify(expected)}`); };
  expect('the model of the request', profile.requestModel, subject.model);
  expect('the effort of the request', profile.effort, subject.thinking);
  expect('the declared tools', profile.toolNames.join(','), toolsOf(run.condition, run.haystack).join(','));
  expect('whether the last item of the conversation is the prompt', profile.lastIsPrompt, true);
  expect('the mentions of the run\'s own directories', profile.scratchMentions, 0);
  expect('the mentions of the servers\' tokens, addresses and directories', profile.secretMentions, 0);
  expect('the mentions of the working directory', profile.workMentions, 1);
  expect('the mentions of the working directory in the system prompt', profile.workMentionsInSystem, 1);
  if (baseline !== null) {
    const cell = baseline.cells[cellKey(run)];
    if (cell === undefined) faults.push(`no baseline of the cell ${cellKey(run)}`);
    else {
      expect('the system prompt', profile.systemSha256, cell.systemSha256);
      expect('the tool definitions', profile.toolsSha256, cell.toolsSha256);
      expect('the seeded history', profile.historySha256, cell.historySha256);
      expect('the bundle of extensions', run.extensions, cell.extensions);
    }
  }
  return faults;
}

export const committedBaseline = () => existsSync(PROFILES_FILE) ? JSON.parse(readFileSync(PROFILES_FILE, 'utf8')) : { cells: {} };

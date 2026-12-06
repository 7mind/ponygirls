#!/usr/bin/env node
/**
 * Builds the first request of the cells named (CONDITION/present or CONDITION/absent, for both subjects) against
 * the running fixture and stops it before it is sent: no model is asked. Checks each against the protocol and adds
 * its baseline to profiles.json; a cell that is there already must come out equal. For a cell `absent` the Haystack
 * server is stopped while its requests are built and started again. For a condition with `recall` the baseline
 * holds the description of `recall` that the subject is sent.
 *
 *   node verify-dry.mjs --cells A/present,B/present,A/absent --pi PI_PACKAGE --extensions-b BUNDLE --extensions-b2 BUNDLE|none \
 *     --prepared PREPARED_DIRECTORY --control CONTROL_DIRECTORY --auth PI_AUTH_FILE --gateway-extension PATH
 */
import { spawnSync } from 'node:child_process';
import { copyFileSync, existsSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { namedArguments } from '../semantic-check/arguments.mjs';
import { PROFILES_FILE, cellKey, committedBaseline, profileFaults } from './profiles.mjs';
import { RECALL_TOOL, RUN_DEADLINE_MS, SUBJECTS, promptOf } from './settings.mjs';

const HERE = dirname(fileURLToPath(import.meta.url));
const NAMES = ['cells', 'pi', 'extensions-b', 'extensions-b2', 'prepared', 'control', 'auth', 'gateway-extension'];
const options = namedArguments(process.argv.slice(2), NAMES, `usage: node verify-dry.mjs ${NAMES.map((name) => `--${name} VALUE`).join(' ')}`);
const PROMPT = promptOf('Which command printed the longest output?');
const control = (name) => join(options.control, name);
const waitFor = (check) => { const end = Date.now() + 120_000; while (!check()) { if (Date.now() > end) throw new Error('the Haystack server did not change its state'); spawnSync('sleep', ['0.2']); } };

const baseline = committedBaseline();
const scratch = mkdtempSync(join(process.env.XDG_RUNTIME_DIR, 'v-'));
try {
  const cells = options.cells.split(',').map((cell) => cell.split('/'));
  // The cells with the server present first, then those without it.
  for (const [condition, presence] of [...cells.filter(([, presence]) => presence === 'present'), ...cells.filter(([, presence]) => presence === 'absent')]) {
    const haystack = presence === 'absent' ? 'absent' : 'up';
    if (haystack === 'absent' && !existsSync(control('haystack-stopped'))) { writeFileSync(control('stop-haystack'), ''); waitFor(() => existsSync(control('haystack-stopped'))); }
    for (const subject of SUBJECTS) {
      const recordFile = join(scratch, `${subject.id}-${condition}-${presence}.json`);
      const provider = subject.id === 'fable' ? ['--auth', 'none', '--provider-extension', options['gateway-extension']] : ['--auth', options.auth, '--provider-extension', 'none'];
      const run = spawnSync(process.execPath, [join(HERE, 'run-one.mjs'), '--pi', options.pi, '--extensions', condition === 'B2' ? options['extensions-b2'] : options['extensions-b'], '--prepared', options.prepared, '--control', options.control, '--record', recordFile,
        '--run', `dry-${subject.id}-${condition}-${presence}`, '--subject', subject.id, '--condition', condition, '--haystack', haystack, '--question', 'none', '--prompt', PROMPT, ...provider, '--dry', 'yes'],
      { stdio: ['ignore', 'ignore', 'inherit'], timeout: RUN_DEADLINE_MS });
      if (run.status !== 0) throw new Error(`the dry run of ${subject.id} ${condition}/${presence} failed`);
      const record = JSON.parse(readFileSync(recordFile, 'utf8'));
      if (record.requests !== 1 || record.errors.length !== 0 || record.messages.some((message) => message.role !== 'assistant' || message.stopReason !== 'aborted' || message.text !== '' || message.toolCalls.length > 0)) {
        throw new Error(`the dry run of ${subject.id} ${condition}/${presence} did not stop at its first request: ${JSON.stringify(record.errors)}`);
      }
      if (!record.readiness.historianStatus.startsWith('Historian OFF')) throw new Error(`${subject.id} ${condition}/${presence}: the Historian is not off`);
      if (record.readiness.hidden.some((entry) => !entry.endsWith(':hidden') && !(haystack === 'absent' && entry === 'mcp__haystack__put:not registered'))) throw new Error(`a tool that writes is not hidden: ${record.readiness.hidden.join(', ')}`);
      const faults = profileFaults(record, null);
      if (faults.length > 0) throw new Error(`${subject.id} ${condition}/${presence}: ${faults.join('; ')}`);
      const recall = record.profile.tools.find((tool) => tool.name === RECALL_TOOL);
      const cell = { systemSha256: record.profile.systemSha256, toolsSha256: record.profile.toolsSha256, historySha256: record.profile.historySha256, extensions: record.run.extensions, toolNames: record.profile.toolNames, recallDescription: recall === undefined ? null : recall.description };
      const key = cellKey(record.run);
      if (baseline.cells[key] !== undefined && JSON.stringify(baseline.cells[key]) !== JSON.stringify(cell)) throw new Error(`${key}: the first request is not the committed baseline's`);
      baseline.cells[key] = cell;
      if (baseline.system === undefined) baseline.system = record.profile.system;
      console.log(`${key}: model ${record.profile.requestModel}, effort ${record.profile.effort}, tools [${record.profile.toolNames}], bundle ${record.run.extensions}, system ${record.profile.systemSha256.slice(0, 12)}, tools ${record.profile.toolsSha256.slice(0, 12)}, ${record.profile.payloadChars} characters`);
    }
  }
  writeFileSync(PROFILES_FILE, `${JSON.stringify(baseline, null, 1)}\n`);
  copyFileSync(join(options.prepared, 'prepared.json'), join(HERE, 'prepared.json'));
} finally {
  if (existsSync(control('haystack-stopped'))) { writeFileSync(control('start-haystack'), ''); waitFor(() => existsSync(control('haystack-started')) && !existsSync(control('haystack-stopped'))); }
  rmSync(scratch, { recursive: true, force: true });
}

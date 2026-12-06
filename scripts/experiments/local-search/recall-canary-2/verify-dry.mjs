#!/usr/bin/env node
/**
 * Builds the first request of every subject and arm and stops it before it is sent: no model is asked. Checks each
 * request against the protocol and writes the baseline profiles.json, with which every later run's first request is
 * compared, and a copy of prepared.json. Fails on any fault. The services must be up (up.sh): the session connects
 * to them, since the tools it declares are theirs.
 *
 *   node verify-dry.mjs --pi PI_PACKAGE --extensions EXTENSIONS_BUNDLE --prepared PREPARED_DIRECTORY --control CONTROL_DIRECTORY --auth PI_AUTH_FILE --gateway-extension PATH
 */
import { spawnSync } from 'node:child_process';
import { copyFileSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { namedArguments } from '../semantic-check/arguments.mjs';
import { PROFILES_FILE, baselineOf, profileFaults } from './profiles.mjs';
import { ARMS, RUN_DEADLINE_MS, SUBJECTS, promptOf } from './settings.mjs';

const HERE = dirname(fileURLToPath(import.meta.url));
const NAMES = ['pi', 'extensions', 'prepared', 'control', 'auth', 'gateway-extension'];
const options = namedArguments(process.argv.slice(2), NAMES, `usage: node verify-dry.mjs ${NAMES.map((name) => `--${name} VALUE`).join(' ')}`);
/** A question of no class: the request is built for it and never sent. */
const PROMPT = promptOf('Which command printed the longest output?');

const scratch = mkdtempSync(join(process.env.XDG_RUNTIME_DIR, 'v-'));
const records = [];
try {
  for (const subject of SUBJECTS) for (const arm of ARMS) {
    const recordFile = join(scratch, `${subject.id}-${arm}.json`);
    const provider = subject.id === 'fable' ? ['--auth', 'none', '--provider-extension', options['gateway-extension']] : ['--auth', options.auth, '--provider-extension', 'none'];
    const run = spawnSync(process.execPath, [join(HERE, 'run-one.mjs'), '--pi', options.pi, '--extensions', options.extensions, '--prepared', options.prepared, '--state', join(options.control, 'state.json'), '--record', recordFile,
      '--run', `dry-${subject.id}-${arm}`, '--subject', subject.id, '--arm', arm, '--hold', 'none', '--question', 'none', '--prompt', PROMPT, ...provider, '--dry', 'yes'],
    { stdio: ['ignore', 'ignore', 'inherit'], timeout: RUN_DEADLINE_MS });
    if (run.status !== 0) throw new Error(`the dry run of ${subject.id} ${arm} failed`);
    const record = JSON.parse(readFileSync(recordFile, 'utf8'));
    // The request that was stopped is recorded as an aborted reply that holds nothing.
    if (record.requests !== 1 || record.errors.length !== 0 || record.messages.some((message) => message.role !== 'assistant' || message.stopReason !== 'aborted' || message.text !== '' || message.toolCalls.length > 0)) {
      throw new Error(`the dry run of ${subject.id} ${arm} did not stop at its first request: ${JSON.stringify(record.errors)}`);
    }
    if (!record.readiness.historianStatus.startsWith('Historian OFF')) throw new Error(`${subject.id} ${arm}: the Historian is not off`);
    const faults = profileFaults(record, null);
    if (faults.length > 0) throw new Error(`${subject.id} ${arm}: ${faults.join('; ')}`);
    records.push(record);
    console.log(`${subject.id} ${arm}: model ${record.profile.requestModel}, effort ${record.profile.effort}, tools [${record.profile.toolNames}], ${record.profile.conversationItems} items of conversation, ${record.profile.payloadChars} characters; the servers' tools registered after ${record.readiness.connectMs} ms`);
  }
  const baseline = baselineOf(records);
  writeFileSync(PROFILES_FILE, `${JSON.stringify(baseline, null, 1)}\n`);
  copyFileSync(join(options.prepared, 'prepared.json'), join(HERE, 'prepared.json'));
  console.log(`one system prompt (${baseline.systemSha256.slice(0, 12)}, ${baseline.system.length} characters); profiles.json and prepared.json written`);
} finally {
  rmSync(scratch, { recursive: true, force: true });
}

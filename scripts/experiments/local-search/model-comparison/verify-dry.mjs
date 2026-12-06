#!/usr/bin/env node
/**
 * Builds the first request of every cell (subject, arm, history) and stops it before it is sent: no model is asked.
 * Checks each request against the protocol and writes the baseline profiles.json, with which every later run's
 * first request is compared. Fails on any fault.
 *
 *   node verify-dry.mjs --pi PI_PACKAGE --extensions EXTENSIONS_BUNDLE --prepared PREPARED_DIRECTORY \
 *     --operation-url URL --manifest-url URL --key-file PATH --auth PI_AUTH_FILE --gateway-extension PATH
 */
import { spawnSync } from 'node:child_process';
import { copyFileSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { namedArguments } from '../semantic-check/arguments.mjs';
import { PROFILES_FILE, baselineOf, profileFaults } from './profiles.mjs';
import { ARMS, HISTORIES, RUN_DEADLINE_MS, SUBJECTS, promptOf } from './settings.mjs';

const HERE = dirname(fileURLToPath(import.meta.url));
const NAMES = ['pi', 'extensions', 'prepared', 'operation-url', 'manifest-url', 'key-file', 'auth', 'gateway-extension'];
const options = namedArguments(process.argv.slice(2), NAMES, `usage: node verify-dry.mjs ${NAMES.map((name) => `--${name} VALUE`).join(' ')}`);
/** A question of no class: the request is built for it and never sent. */
const PROMPT = promptOf('Which command printed the longest output?');

const scratch = mkdtempSync(join(tmpdir(), 'v-'));
const records = [];
try {
  for (const subject of SUBJECTS) for (const arm of ARMS) for (const history of HISTORIES) {
    const recordFile = join(scratch, `${subject.id}-${arm}-${history}.json`);
    const provider = subject.id === 'fable' ? ['--auth', 'none', '--provider-extension', options['gateway-extension']] : ['--auth', options.auth, '--provider-extension', 'none'];
    const run = spawnSync(process.execPath, [join(HERE, 'run-one.mjs'), '--pi', options.pi, '--extensions', options.extensions, '--prepared', options.prepared, '--record', recordFile,
      '--run', `dry-${subject.id}-${arm}${history}`, '--subject', subject.id, '--arm', arm, '--history', history, '--question', 'none', '--prompt', PROMPT,
      '--operation-url', options['operation-url'], '--manifest-url', options['manifest-url'], '--key-file', options['key-file'], ...provider, '--dry', 'yes'], { stdio: ['ignore', 'ignore', 'inherit'], timeout: RUN_DEADLINE_MS });
    if (run.status !== 0) throw new Error(`the dry run of ${subject.id} ${arm} ${history} failed`);
    const record = JSON.parse(readFileSync(recordFile, 'utf8'));
    // The request that was stopped is recorded as an aborted reply that holds nothing.
    if (record.requests !== 1 || record.errors.length !== 0 || record.messages.some((message) => message.role !== 'assistant' || message.stopReason !== 'aborted' || message.text !== '' || message.toolCalls.length > 0)) throw new Error(`the dry run of ${subject.id} ${arm} ${history} did not stop at its first request: ${JSON.stringify(record.errors)}`);
    const faults = profileFaults(record, null);
    if (faults.length > 0) throw new Error(`${subject.id} ${arm} ${history}: ${faults.join('; ')}`);
    records.push(record);
    console.log(`${subject.id} ${arm} ${history}: model ${record.profile.requestModel}, effort ${record.profile.effort}, tools [${record.profile.toolNames}], ${record.profile.conversationItems} items of conversation, ${record.profile.payloadChars} characters; ready after ${record.readiness.boundaries} boundaries, ${record.readiness.milliseconds} ms`);
  }
  const baseline = baselineOf(records);
  writeFileSync(PROFILES_FILE, `${JSON.stringify(baseline, null, 1)}\n`);
  copyFileSync(join(options.prepared, 'prepared.json'), join(HERE, 'prepared.json'));
  console.log(`one system prompt (${baseline.systemSha256.slice(0, 12)}, ${baseline.system.length} characters); profiles.json and prepared.json written`);
} finally {
  rmSync(scratch, { recursive: true, force: true });
}

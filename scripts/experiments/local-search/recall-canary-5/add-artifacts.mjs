#!/usr/bin/env node
/**
 * Uploads this canary's further artifacts to the fixture's Manure, with the fixture's own client and connection
 * (both read from the control directory's state.json, which the second canary's services write), and waits until
 * a search of the server finds every artifact with nothing pending. Refuses a server that is not on this host's
 * loopback address: nothing of this goes to a real service.
 *
 *   node add-artifacts.mjs --control CONTROL_DIRECTORY --project PROJECT_DIRECTORY
 */
import { execFileSync } from 'node:child_process';
import { mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { namedArguments } from '../semantic-check/arguments.mjs';
import { ARTIFACTS, ARTIFACT_PAYLOAD, OTHER_ARTIFACTS } from '../recall-canary-2/content.mjs';
import { PILOT_READ_ARTIFACTS, READ_ARTIFACTS } from './content.mjs';

const options = namedArguments(process.argv.slice(2), ['control', 'project'], 'usage: node add-artifacts.mjs --control DIRECTORY --project DIRECTORY');
const server = JSON.parse(readFileSync(join(options.control, 'state.json'), 'utf8')).mcp.mcpServers.manure;
if (!/^http:\/\/127\.0\.0\.1:[0-9]+$/u.test(server.env.MANURE_URL)) throw new Error('the Manure of the fixture is not on the loopback address');
const client = join(dirname(server.command), 'manure');
const env = { ...process.env, ...server.env };
const scratch = mkdtempSync(join(options.control, 'further-'));
try {
  const all = [...READ_ARTIFACTS, ...PILOT_READ_ARTIFACTS];
  all.forEach((item, index) => {
    const path = join(scratch, `further-${index}.txt`);
    writeFileSync(path, ARTIFACT_PAYLOAD);
    execFileSync(client, ['upload', path, '--access', 'internal', '--name', item.name, ...item.tags.flatMap((tag) => ['--tag', tag]), '--hostname', item.hostname, '--project-path', options.project, '--json'], { env, stdio: ['ignore', 'ignore', 'inherit'], timeout: 120_000 });
  });
  // The client's page says what is pending in `pending`: nothing, or an empty value, where the search is whole.
  const pending = (page) => page.pending === null || page.pending === undefined || page.pending === false || page.pending === 0;
  const expected = ARTIFACTS.length + OTHER_ARTIFACTS.length + all.length;
  const until = Date.now() + 180_000;
  for (;;) {
    const page = JSON.parse(execFileSync(client, ['search', 'mode:hybrid text:"report"', '--limit', '50', '--json'], { env, encoding: 'utf8', timeout: 60_000 }));
    if (pending(page) && page.hits.length === expected) break;
    if (Date.now() > until) throw new Error(`Manure's search is not whole: ${page.hits.length} of ${expected} artifacts, pending: ${JSON.stringify(page.pending)}`);
    await new Promise((done) => setTimeout(done, 1000));
  }
  console.log(`manure: ${all.length} further artifacts uploaded; a search finds all ${expected}`);
} finally { rmSync(scratch, { recursive: true, force: true }); }

#!/usr/bin/env node
/**
 * The direct call of every read that a counted run made through `recall` from a hit's line, for the comparison of
 * the rule's fourth line, where no stored run made that call directly. A tool of an MCP server is called at the
 * fixture's server itself (the connection is the control directory's state.json); a local tool through a session
 * in probe mode (run-one.generated.mjs `--probe`), whose command line is given after `--`. Writes runs/replay.json:
 * the call's key and the text. The fixture must be the one the runs were made against, still up.
 *
 *   node replay.mjs --control CONTROL_DIRECTORY [--batch BATCH] -- node run-one.generated.mjs … --probe      (the probe file's path is appended)
 */
import { execFileSync, spawn } from 'node:child_process';
import { existsSync, readFileSync, writeFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { measuredRuns } from './measure.mjs';

const HERE = dirname(fileURLToPath(import.meta.url));
const split = process.argv.indexOf('--');
const control = process.argv[process.argv.indexOf('--control') + 1];
const probeCommand = split === -1 ? null : process.argv.slice(split + 1);
const batch = process.argv.includes('--batch') ? process.argv[process.argv.indexOf('--batch') + 1] : 'counted';
const runs = measuredRuns(join(HERE, 'runs', batch));
const direct = new Set(runs.flatMap((run) => run.ownReads.filter((read) => read.answered).map((read) => read.key)));
const wanted = new Map();
for (const run of runs) for (const read of run.viaRecall) if (read.fromLine && read.status === 'read' && !direct.has(read.key)) wanted.set(read.key, { tool: read.tool, args: JSON.parse(read.key.slice(read.tool.length + 1)) });

const servers = JSON.parse(readFileSync(join(control, 'state.json'), 'utf8')).mcp.mcpServers;
const messages = (tool, args) => [{ jsonrpc: '2.0', id: 1, method: 'initialize', params: { protocolVersion: '2025-03-26', capabilities: {}, clientInfo: { name: 'replay', version: '0' } } }, { jsonrpc: '2.0', method: 'notifications/initialized' }, { jsonrpc: '2.0', id: 2, method: 'tools/call', params: { name: tool, arguments: args } }];
const textOf = (reply) => { if (reply.result === undefined || reply.result.isError === true) throw new Error(`the server refused: ${JSON.stringify(reply).slice(0, 300)}`); return reply.result.content.map((part) => part.type === 'text' ? part.text : '').join(''); };
async function overHttp(server, tool, args) {
  let session = null;
  let last = null;
  for (const message of messages(tool, args)) {
    const response = await fetch(server.url, { method: 'POST', headers: { 'Content-Type': 'application/json', Accept: 'application/json, text/event-stream', ...server.headers, ...(session === null ? {} : { 'Mcp-Session-Id': session }) }, body: JSON.stringify(message) });
    session = response.headers.get('mcp-session-id') ?? session;
    const body = await response.text();
    if (message.id === 2) for (const line of body.split('\n')) { const text = line.startsWith('data:') ? line.slice(5).trim() : line.trim(); if (text.startsWith('{')) last = JSON.parse(text); }
  }
  return textOf(last);
}
function overStdio(server, tool, args) {
  return new Promise((resolve, reject) => {
    const child = spawn(server.command, server.args ?? [], { env: { ...process.env, ...server.env }, stdio: ['pipe', 'pipe', 'ignore'] });
    let buffered = '';
    const timer = setTimeout(() => { child.kill(); reject(new Error('no answer of the server within 30 s')); }, 30_000);
    child.stdout.on('data', (chunk) => {
      buffered += chunk;
      for (const line of buffered.split('\n').slice(0, -1)) { const reply = JSON.parse(line); if (reply.id === 2) { clearTimeout(timer); child.kill(); try { resolve(textOf(reply)); } catch (error) { reject(error); } } }
      buffered = buffered.slice(buffered.lastIndexOf('\n') + 1);
    });
    for (const message of messages(tool, args)) child.stdin.write(`${JSON.stringify(message)}\n`);
  });
}
const replayFile = join(HERE, 'runs', 'replay.json');
// What an earlier call of this script replayed is kept: the keys are whole calls.
const replayed = existsSync(replayFile) ? JSON.parse(readFileSync(replayFile, 'utf8')) : {};
const local = [];
for (const [key, call] of wanted) {
  const mcp = /^mcp__([a-z]+)__(.+)$/u.exec(call.tool);
  if (mcp === null) { local.push({ key, ...call }); continue; }
  const server = servers[mcp[1]];
  replayed[key] = { by: 'the server itself', text: await (server.type === 'http' ? overHttp(server, mcp[2], call.args) : overStdio(server, mcp[2], call.args)) };
}
if (local.length > 0) {
  if (probeCommand === null) throw new Error(`${local.length} reads of local tools need a session in probe mode: give its command after --`);
  const probeFile = join(control, 'replay-probe.json');
  const recordFile = probeCommand[probeCommand.indexOf('--record') + 1];
  writeFileSync(probeFile, JSON.stringify(local.map(({ tool, args }) => ({ tool, args }))));
  try { execFileSync(probeCommand[0], [...probeCommand.slice(1), probeFile], { stdio: 'ignore', timeout: 300_000 }); } catch { /* a probe run ends as a failed run: it has no answer */ }
  if (!existsSync(recordFile)) throw new Error('the probe wrote no record');
  const { probe } = JSON.parse(readFileSync(recordFile, 'utf8'));
  local.forEach((call, index) => { replayed[call.key] = probe[index].isError ? { by: 'a session in probe mode', error: probe[index].text } : { by: 'a session in probe mode', text: probe[index].text }; });
}
writeFileSync(replayFile, `${JSON.stringify(replayed, null, 1)}\n`);
console.log(`${wanted.size} reads replayed (${local.length} of local tools); ${direct.size} calls were made directly in the runs`);

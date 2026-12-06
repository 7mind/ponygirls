#!/usr/bin/env node
/** Reads the stored canary runs and says, from the tool's recorded answers and from the first request, whether the session is as registered. Exits with 1 on a fault.   node canary-check.mjs */
import { readFileSync, readdirSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { OWN_PROJECT, SESSIONS } from './fixture.mjs';
import { hitLines, pages, readCalls, toolFindings } from './measure.mjs';
import { committedBaseline, profileFaults } from './profiles.mjs';
import { sessionsMentioning } from './questions.mjs';

const directory = join(dirname(fileURLToPath(import.meta.url)), 'runs', 'canary');
const baseline = committedBaseline();
const own = SESSIONS.filter((session) => session.project === OWN_PROJECT).length;
let faulty = 0;
for (const name of readdirSync(directory).filter((file) => file.endsWith('.json')).sort()) {
  const record = JSON.parse(readFileSync(join(directory, name), 'utf8'));
  const faults = profileFaults(record, baseline);
  const need = (holds, what) => { if (!holds) faults.push(what); };
  const results = new Map(record.messages.filter((message) => message.role === 'toolResult').map((message) => [message.toolCallId, message]));
  const calls = record.messages.filter((message) => message.role === 'assistant').flatMap((message) => message.toolCalls).map((call) => ({ args: call.arguments, result: results.get(call.id) }));
  const text = (call) => call !== undefined && call.result !== undefined && !call.result.isError ? call.result.text : '';
  const of = (holds) => calls.filter((call) => holds(call.args));
  if (record.status !== 'completed') faults.push(`the run ended as ${record.status}: ${record.errors.join('; ')}`);
  need(baseline.cells[record.run.subject].description.startsWith('Find, list and read the earlier Pi sessions of this host'), 'the description of the tool is not in the first request');
  need(record.readiness !== null && record.readiness.built && record.readiness.files >= SESSIONS.length && record.worker.aliveAfter === false, 'the index of the run was not whole, or its worker did not end');
  const lists = of((args) => args.action === 'list');
  // The own project's sessions, and the asking session where its file is indexed already; with scope all every session.
  const total = (answer) => { const found = /^(\d+) sessions?, newest first/mu.exec(answer); return found === null ? null : Number(found[1]); };
  need(lists.length === 2 && [own, own + 1].includes(total(text(lists[0]))), `list counts ${total(text(lists[0]))} sessions of the project, ${own} or ${own + 1} expected`);
  need(lists.length === 2 && total(text(lists[1])) !== null, 'the second page of the list, asked with its view, was not given');
  const words = of((args) => args.action === 'find' && args.query === 'eviction policy')[0];
  need(/eviction policy: lfu-aged/u.test(text(words)) && /matches in the activity only; tool result/u.test(text(words)), 'find by words does not show the tool result with the eviction policy');
  const reads = readCalls(record);
  need(reads.some((read) => read.kind === 'hit' && read.valid), `no valid read from a hit's line: ${JSON.stringify(reads)}`);
  const all = of((args) => args.action === 'find' && args.query === 'kiln')[0];
  need(/sessions? match/u.test(text(all)) && hitLines(text(all)).length >= 2 && /project \S+lampworks/u.test(text(all)), 'find with scope all does not reach the other project');
  const literal = of((args) => args.action === 'find' && args.mode === 'literal')[0];
  need(/ScoreboardMergeSpec/u.test(text(literal)) && /matches in the conversation/u.test(text(literal)), 'the literal is not found in the conversation');
  const counted = of((args) => args.action === 'find' && args.query === 'watermark');
  const matching = sessionsMentioning('watermark').length;
  const said = (answer) => { const found = /^(\d+) sessions? match/mu.exec(answer); return found === null ? null : Number(found[1]); };
  need(counted.length === 2 && [matching, matching + 1].includes(said(text(counted[0]))), `find counts ${counted.length === 0 ? null : said(text(counted[0]))} sessions for watermark, ${matching} or ${matching + 1} expected`);
  const paged = pages(record);
  need(paged.asked >= 2 && paged.withView >= 2, `pages were not asked with their view: ${JSON.stringify(paged)}`);
  const findings = toolFindings(record);
  console.log(`${record.run.id}: ${faults.length === 0 ? 'as registered' : faults.join('; ')} (${calls.length} calls, ${record.requests} requests, ${Math.round(record.run.durationMs / 1000)} s; index whole after ${record.readiness === null ? '?' : record.readiness.milliseconds} ms; list ${total(text(lists[0]))} and ${lists.length < 2 ? '?' : total(text(lists[1]))}; watermark ${counted.length === 0 ? '?' : said(text(counted[0]))}; pages ${JSON.stringify(paged)}; errors ${JSON.stringify(findings.errors.map((error) => error.text.slice(0, 120)))}; notes ${JSON.stringify(findings.notes)})`);
  if (faults.length > 0) faulty += 1;
}
process.exitCode = faulty === 0 ? 0 : 1;

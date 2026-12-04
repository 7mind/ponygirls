// Writes what the grader reads of stored runs, without the request payloads: one JSON line per run, gzipped.
// Usage: node export-results.mjs TARGET_DIR RUN_DIR...   (RUN_DIR is a run directory of pilot.mjs)
// An error text is kept without the addresses a provider puts into it: they name the provider's site, not the run.
import { existsSync, mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import { basename, join } from 'node:path';
import { gzipSync } from 'node:zlib';
import { loadRuns } from './analyze.mjs';

const [target, ...sources] = process.argv.slice(2);
if (target === undefined || sources.length === 0) throw new Error('Usage: node export-results.mjs TARGET_DIR RUN_DIR...');
mkdirSync(target, { recursive: true });
const withoutAddresses = text => text.replace(/https?:\/\/[^\s"'\\]+/g, '<address>');
for (const source of sources) {
  // A run that was stopped before its end wrote no summary: its finished sessions are kept, and the note says so.
  const summary = existsSync(join(source, 'summary.json')) ? JSON.parse(readFileSync(join(source, 'summary.json'), 'utf8')) : { results: loadRuns(source), extensionsDir: 'stopped before its end', searchHubDir: 'no summary' };
  const lines = summary.results.map(run => JSON.stringify({ id: run.id, label: run.label, arm: run.arm, provider: run.provider, model: run.model, thinking: run.thinking, api: run.api, scenario: run.scenario, rep: run.rep,
    status: run.status, requests: run.requests, errors: run.errors.map(withoutAddresses), calls: run.calls, answer: run.answer, stopReason: run.stopReason, usage: run.usage ?? null, respondingModel: run.respondingModel, profile: run.profile,
    ...(run.declared === undefined ? {} : { declared: run.declared }), ...(run.prelude === undefined ? {} : { prelude: run.prelude }), ...(run.openedWith === undefined ? {} : { openedWith: run.openedWith }), ...(run.usages === undefined ? {} : { usages: run.usages }) }));
  writeFileSync(join(target, `${basename(source)}.jsonl.gz`), gzipSync(`${lines.join('\n')}\n`, { level: 9 }));
  console.log(`${basename(source)}: ${lines.length} runs, extensions ${summary.extensionsDir}, search hub ${summary.searchHubDir}`);
}

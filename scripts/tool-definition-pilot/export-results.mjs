// Writes what the grader reads of stored runs, without the request payloads: one JSON line per run.
// Usage: node export-results.mjs TARGET_DIR RUN_DIR...   (RUN_DIR holds the summary.json of pilot.mjs)
import { mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import { basename, join } from 'node:path';

const [target, ...sources] = process.argv.slice(2);
if (target === undefined || sources.length === 0) throw new Error('Usage: node export-results.mjs TARGET_DIR RUN_DIR...');
mkdirSync(target, { recursive: true });
for (const source of sources) {
  const summary = JSON.parse(readFileSync(join(source, 'summary.json'), 'utf8'));
  const lines = summary.results.map(run => JSON.stringify({ id: run.id, label: run.label, arm: run.arm, provider: run.provider, model: run.model, thinking: run.thinking, api: run.api, scenario: run.scenario, rep: run.rep,
    status: run.status, requests: run.requests, errors: run.errors, calls: run.calls, answer: run.answer, stopReason: run.stopReason, usage: run.usage ?? null, respondingModel: run.respondingModel, profile: run.profile }));
  writeFileSync(join(target, `${basename(source)}.jsonl`), `${lines.join('\n')}\n`);
  console.log(`${basename(source)}: ${lines.length} runs, extensions ${summary.extensionsDir}, search hub ${summary.searchHubDir}`);
}

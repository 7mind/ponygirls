// Amendment 10: a process is the unit. Per variant, the share of sessions with a call whose arguments were not valid
// JSON in each of its processes, and the exact two-sided Mann-Whitney test of every variant against the first.
// Usage: node processes.mjs DIR VARIANT...   (DIR holds <variant>-<n> run directories or <variant>-<n>.jsonl.gz)
import { readdirSync } from 'node:fs';
import { join } from 'node:path';
import { loadRuns } from './analyze.mjs';

const INVALID_JSON = 'Invalid arguments for tool';
/** A process's sessions: how many completed, and in how many a call's arguments were not valid JSON. */
export function share(runs) {
  const done = runs.filter(run => run.status === 'completed');
  return { n: done.length, bad: done.filter(run => run.calls.some(call => call.result !== null && call.result !== undefined && String(call.result.text).startsWith(INVALID_JSON))).length };
}
/** U of `left` against `right`: pairs in which the left value is larger, a tie counting a half. */
export const mannWhitneyU = (left, right) => left.reduce((sum, a) => sum + right.reduce((inner, b) => inner + (a > b ? 1 : a === b ? 0.5 : 0), 0), 0);
/** Exact two-sided p: the share of all splits of the pooled values whose U is at least as far from its mean. */
export function exactTwoSided(left, right) {
  const pooled = [...left, ...right], size = left.length, mean = left.length * right.length / 2, observed = Math.abs(mannWhitneyU(left, right) - mean);
  let total = 0, extreme = 0;
  const walk = (start, chosen) => {
    if (chosen.length === size) { const picked = new Set(chosen); const u = mannWhitneyU(chosen.map(index => pooled[index]), pooled.filter((_, index) => !picked.has(index))); total++; if (Math.abs(u - mean) >= observed - 1e-9) extreme++; return; }
    for (let index = start; index <= pooled.length - (size - chosen.length); index++) walk(index + 1, [...chosen, index]);
  };
  walk(0, []);
  return extreme / total;
}

if (import.meta.url === `file://${process.argv[1]}`) {
  const [dir, ...variants] = process.argv.slice(2);
  if (dir === undefined || variants.length < 2) throw new Error('Usage: node processes.mjs DIR VARIANT VARIANT...');
  const cells = variant => readdirSync(dir).filter(name => new RegExp(`^${variant}-\\d+(\\.jsonl\\.gz)?$`).test(name)).sort().map(name => share(loadRuns(join(dir, name))));
  const rates = Object.fromEntries(variants.map(variant => [variant, cells(variant)]));
  const percent = cell => Math.round(cell.bad / cell.n * 100);
  for (const variant of variants) {
    const mine = rates[variant], bad = mine.reduce((sum, cell) => sum + cell.bad, 0), n = mine.reduce((sum, cell) => sum + cell.n, 0);
    const test = variant === variants[0] ? '' : `; against ${variants[0]}: p ${exactTwoSided(mine.map(cell => cell.bad / cell.n), rates[variants[0]].map(cell => cell.bad / cell.n)).toFixed(3)}`;
    console.log(`${variant.padEnd(3)} ${bad} of ${n} (${Math.round(bad / n * 100)}%); per process, %: ${mine.map(percent).join(' ')}${test}`);
  }
}

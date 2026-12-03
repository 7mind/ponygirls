// How often the readings of the adoption rule fail by chance, and how often they catch a worse candidate: resampling
// of stored runs (README, "Batch 3"). No model is called.
// Usage: node noise.mjs DIR [REPLICATES]   (DIR holds batch 2: <subject>-<A|B>-<cell>.jsonl.gz)
// A replicate draws, for every label and scenario, as many sessions as were stored, with replacement, from a
// population: the reference always from arm B of batch 2 (the shipped wording), the candidate from the same arm
// (nothing changed), from arm A (the wording before batch 2: what a lost effect looks like) or from a mix of both.
import { join } from 'node:path';
import { combinedHolds, evaluateAdoption, pooledReading } from './adoption.mjs';
import { bySubject, loadResults } from './results.mjs';

const [dir, replicatesArgument] = process.argv.slice(2);
if (dir === undefined) throw new Error('Usage: node noise.mjs DIR [REPLICATES]');
const replicates = replicatesArgument === undefined ? 1000 : Number(replicatesArgument);
// A fixed generator (mulberry32), so that the table can be printed again.
let seed = 20261203; const random = () => { seed = (seed + 0x6D2B79F5) | 0; let t = Math.imul(seed ^ (seed >>> 15), 1 | seed); t = (t + Math.imul(t ^ (t >>> 7), 61 | t)) ^ t; return ((t ^ (t >>> 14)) >>> 0) / 4294967296; };
const stored = new Map();
const sessions = label => { if (!stored.has(label)) stored.set(label, bySubject(loadResults(join(dir, `${label}.jsonl.gz`))).own); return stored.get(label); };
const groups = items => { const byScenario = new Map(); for (const item of items) byScenario.set(item.scenario, [...(byScenario.get(item.scenario) ?? []), item]); return byScenario; };
/** As many sessions per scenario as `shape` has, drawn from `population` (same label of another arm, or a mix). */
function draw(shape, populations) {
  const pools = populations.map(groups); const out = [];
  for (const [scenario, items] of groups(shape)) for (let index = 0; index < items.length; index++) {
    const pool = pools[Math.floor(random() * pools.length)].get(scenario); out.push(pool[Math.floor(random() * pool.length)]);
  }
  return out;
}
const CANDIDATES = { 'nothing changed (arm B again)': ['B'], 'a quarter of the effect lost (arms A and B, one to three)': ['A', 'B', 'B', 'B'], 'half of the effect lost (arms A and B in halves)': ['A', 'B'], 'the effect lost (arm A)': ['A'] };
console.log(`${replicates} replicates each; the reference is always drawn from arm B of batch 2.`);
console.log('| Candidate drawn from | registered rule, point 1 as a guard: fails | of that: points 1, 2, 3, 4, 5, 6 | pooled reading: fails | combined reading: fails |');
console.log('|---|---:|---|---:|---:|');
for (const [name, arms] of Object.entries(CANDIDATES)) {
  let failed = 0, pooledFailed = 0, combinedFailed = 0; const byPoint = [0, 0, 0, 0, 0, 0];
  for (let replicate = 0; replicate < replicates; replicate++) {
    const drawn = new Map();
    const load = label => {
      if (!drawn.has(label)) { const [subject, arm, ...cell] = label.split('-'); const shape = sessions(`${subject}-B-${cell.join('-')}`);
        drawn.set(label, draw(shape, (arm === 'R' ? ['B'] : arms).map(source => sessions(`${subject}-${source}-${cell.join('-')}`)))); }
      return drawn.get(label);
    };
    const result = evaluateAdoption(load, { reference: 'R', candidate: 'C', noWorse: true });
    if (!result.holds) failed++;
    result.verdicts.forEach(([number, , pass]) => { if (!pass) byPoint[number - 1]++; });
    const pooled = pooledReading(load, { reference: 'R', candidate: 'C' });
    if (!pooled.holds) pooledFailed++;
    if (!combinedHolds(result, pooled)) combinedFailed++;
  }
  const share = value => `${(value / replicates * 100).toFixed(0)}%`;
  console.log(`| ${name} | ${share(failed)} | ${byPoint.map(share).join(', ')} | ${share(pooledFailed)} | ${share(combinedFailed)} |`);
}

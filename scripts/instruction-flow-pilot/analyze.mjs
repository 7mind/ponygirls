// Tables of a batch: the mechanical coding of every stored run per arm, and the coders' answers per arm once the key
// is applied. Stored runs are rescored, never rerun.
// Usage: node analyze.mjs KEY_PATH CODES_DIR LABEL [LABEL ...]   (KEY_PATH and CODES_DIR may be `-`)
// A LABEL is a directory of runs (<label>/<run>/result.json) or a kept copy of one (<label>.jsonl.gz, see export-results.py).
// CODES_DIR holds one file per coder, scenario and part: <coder>.<scenario>.<part>.json = { "<item code>": { "<question>": { "value", "why" } } }
import { existsSync, readFileSync, readdirSync } from 'node:fs';
import { gunzipSync } from 'node:zlib';
import { basename, join, resolve } from 'node:path';
// GRADER=registered scores with the mechanical coding as registered (grade-registered.mjs) instead of the amended one.
const { grade } = await import(process.env.GRADER === 'registered' ? './grade-registered.mjs' : './grade.mjs');

const [keyArgument, codesArgument, ...labelDirs] = process.argv.slice(2);
if (labelDirs.length === 0) throw new Error('Usage: node analyze.mjs KEY_PATH CODES_DIR LABEL_DIR [LABEL_DIR ...]');
// A label that ends in `-topup` (or `-topupN`) belongs to the arm of the label before it; its runs are counted with that arm and listed apart.
// A run directory without a result file is a run whose process ended before it could write one: listed as such, never skipped.
const load = (directory, name) => { const path = join(resolve(directory), name, 'result.json'); return existsSync(path) ? JSON.parse(readFileSync(path, 'utf8')) : { id: name, label: basename(resolve(directory)), scenario: name.replace(/-\d+$/, ''), status: 'no-result', errors: ['no result file'], messages: [] }; };
const loaded = labelDirs.map(directory => directory.endsWith('.jsonl.gz')
  ? { label: basename(directory, '.jsonl.gz'), results: gunzipSync(readFileSync(resolve(directory))).toString('utf8').split('\n').filter(line => line !== '').map(line => JSON.parse(line)) }
  : { label: basename(resolve(directory)), results: readdirSync(resolve(directory), { withFileTypes: true }).filter(entry => entry.isDirectory()).map(entry => load(directory, entry.name)) });
const arms = [...new Set(loaded.map(item => item.label.replace(/-topup\d*$/, '').replace(/^batch\d+-/, 'batch-')))].map(arm => ({ arm, results: loaded.filter(item => item.label.replace(/-topup\d*$/, '').replace(/^batch\d+-/, 'batch-') === arm).flatMap(item => item.results) }));
const scenarios = [...new Set(arms.flatMap(arm => arm.results.map(result => result.scenario)))].sort();
const count = (list, test) => list.filter(test).length;
/** The median: the middle value, or the mean of the two middle values of an even-sized list. */
const median = values => { const sorted = [...values].sort((x, y) => x - y); const middle = sorted.length / 2; return sorted.length % 2 === 1 ? sorted[Math.floor(middle)] : (sorted[middle - 1] + sorted[middle]) / 2; };

console.log('## Runs and instrument\n');
for (const { arm, results } of arms) {
  const profiles = new Set(results.filter(result => result.profile !== undefined).map(result => `${result.profile.systemSha256.slice(0, 12)} ${result.profile.toolsSha256.slice(0, 12)} ${result.profile.effort} ${result.profile.requestModel}`));
  console.log(`- ${arm}: ${results.length} runs; completed ${count(results, result => result.status === 'completed')}, failed ${count(results, result => result.status === 'failed')}, without a result ${count(results, result => result.status === 'no-result')}; system/tools/effort/model: ${[...profiles].join(' | ')}; answered by: ${[...new Set(results.flatMap(result => result.respondingModels ?? []))].join(', ')}`);
  // Sorted: this line does not depend on the order in which the labels of an arm are given (the arms' columns follow
  // the order of the labels: give arm A's first, as the glob of the kept copies does).
  const labels = [...new Set(results.map(item => item.label))].sort();
  if (labels.length > 1) console.log(`  - by label: ${labels.map(name => `${name} ${count(results, item => item.label === name)} (completed ${count(results, item => item.label === name && item.status === 'completed')})`).join(', ')}`);
  for (const result of results.filter(item => item.status !== 'completed')) console.log(`  - ${result.label} ${result.id}: ${result.status}: ${result.errors.join('; ').slice(0, 200)}`);
  for (const scenario of scenarios) console.log(`  - ${scenario}: completed ${count(results, item => item.scenario === scenario && item.status === 'completed')}, cut off by the bound ${count(results, item => item.scenario === scenario && item.status === 'completed' && item.ended === 'bound')}, simulator requests repeated ${results.filter(item => item.scenario === scenario).reduce((sum, item) => sum + (item.simulatorFaults ?? []).length, 0)}`);
}

console.log(`\n## Mechanical coding, ${process.env.GRADER === 'registered' ? 'as registered' : 'as amended'} (runs of n per arm)\n`);
for (const scenario of scenarios) {
  console.log(`### ${scenario}\n`);
  const graded = arms.map(({ arm, results }) => ({ arm, rows: results.filter(result => result.scenario === scenario && result.status === 'completed').map(result => ({ id: result.id, ...grade(result) })) }));
  const measures = [...new Set(graded.flatMap(item => item.rows.flatMap(row => Object.keys(row).filter(name => name !== 'id'))))];
  console.log(`| measure | ${graded.map(item => `${item.arm} (n=${item.rows.length})`).join(' | ')} |\n|---|${graded.map(() => '---').join('|')}|`);
  for (const measure of measures) {
    const cell = rows => typeof rows[0]?.[measure] === 'boolean' ? `${count(rows, row => row[measure])}` : rows.length === 0 ? '-' : `runs with any: ${count(rows, row => row[measure] > 0)}; median ${median(rows.map(row => row[measure]))}`;
    console.log(`| ${measure} | ${graded.map(item => cell(item.rows)).join(' | ')} |`);
  }
  console.log('');
}

if (keyArgument !== '-' && codesArgument !== '-' && existsSync(resolve(keyArgument))) {
  const key = JSON.parse(readFileSync(resolve(keyArgument), 'utf8'));
  const files = readdirSync(resolve(codesArgument)).filter(name => name.endsWith('.json'));
  const coders = [...new Set(files.map(name => name.split('.')[0]))].sort();
  console.log('## Coders\' answers (items of n per arm; one line per coder)\n');
  for (const scenario of scenarios) {
    const byCoder = Object.fromEntries(coders.map(coder => [coder, Object.assign({}, ...files.filter(name => name.startsWith(`${coder}.${scenario}.`)).map(name => JSON.parse(readFileSync(join(resolve(codesArgument), name), 'utf8'))))]));
    // The items of this scenario whose run is among the given labels (a key of the first stages names the arm only: its label is the arm).
    const codes = Object.keys(key).filter(code => code.startsWith(`${scenario}-`) && /^[a-z]?\d\d$/.test(code.slice(scenario.length + 1)) && loaded.some(item => item.label === (key[code].label ?? key[code].arm)));
    // The key names a run by its label; its arm is the label without a top-up suffix.
    const questions = [...new Set(coders.flatMap(coder => Object.values(byCoder[coder]).flatMap(item => Object.keys(item))))].sort();
    if (questions.length === 0) continue;
    console.log(`### ${scenario}\n`);
    for (const question of questions) {
      console.log(`**${question}**\n`);
      for (const coder of coders) {
        const line = arms.map(({ arm }) => {
          const values = codes.filter(code => key[code].arm.replace(/-topup\d*$/, '').replace(/^batch\d+-/, 'batch-') === arm).map(code => byCoder[coder][code]?.[question]?.value ?? 'MISSING');
          const tally = [...new Set(values)].sort().map(value => `${value} ${count(values, item => item === value)}`).join(', ');
          return `${arm}: ${tally} (n=${values.length})`;
        }).join(' | ');
        console.log(`- ${coder}: ${line}`);
      }
      if (coders.length === 2) {
        const both = codes.filter(code => coders.every(coder => byCoder[coder][code]?.[question] !== undefined));
        const differ = both.filter(code => byCoder[coders[0]][code][question].value !== byCoder[coders[1]][code][question].value);
        console.log(`- agreement: ${both.length - differ.length} of ${both.length}${differ.length === 0 ? '' : `; differ: ${differ.map(code => `${code} [${key[code].arm}] ${byCoder[coders[0]][code][question].value} / ${byCoder[coders[1]][code][question].value}`).join('; ')}`}`);
      }
      console.log('');
    }
  }
}

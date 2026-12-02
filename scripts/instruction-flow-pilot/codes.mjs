// Checks one coder's answer for one part against the codebook and the part's items, and stores it for analyze.mjs.
// Usage: node codes.mjs CODING_DIR CODES_DIR CODER PART_FILE_NAME ANSWER_FILE
// Exit 1 with the list of what is missing or not allowed; nothing is stored then.
import { mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const [codingArgument, codesArgument, coder, partName, answerArgument] = process.argv.slice(2);
if ([codingArgument, codesArgument, coder, partName, answerArgument].includes(undefined)) throw new Error('Usage: node codes.mjs CODING_DIR CODES_DIR CODER PART_FILE_NAME ANSWER_FILE');
if (!/^[a-z0-9]+$/.test(coder)) throw new Error('CODER is lower-case letters and digits (it is the first part of the stored file name)');

/** The questions of each codebook section with their allowed values: section header -> { question id -> [values] }. */
export function codebook(text) {
  const sections = new Map(); let questions = null; let current = null;
  for (const line of text.split('\n')) {
    const header = /^## (.+)$/.exec(line); const question = /^- \*\*([A-Z]\d+) [a-z_0-9]+\.\*\*/.exec(line);
    if (header !== null) { questions = {}; sections.set(header[1], questions); current = null; continue; }
    if (questions === null) continue;
    if (question !== null) { current = question[1]; questions[current] = []; }
    if (current !== null) for (const value of line.matchAll(/`([a-z][a-z0-9-]*)`/g)) questions[current].push(value[1]);
  }
  // Every question also allows `not-reached` (the codebook's first paragraph).
  for (const section of sections.values()) for (const allowed of Object.values(section)) if (!allowed.includes('not-reached')) allowed.push('not-reached');
  return sections;
}

const here = dirname(fileURLToPath(import.meta.url));
const part = JSON.parse(readFileSync(join(resolve(codingArgument), 'parts.json'), 'utf8')).find(item => item.name === partName);
if (part === undefined) throw new Error(`parts.json does not list ${partName}`);
const section = [...codebook(readFileSync(join(here, 'CODEBOOK.md'), 'utf8'))].find(([header]) => new RegExp(`(^|[ ,])${part.scenario}([ ,(]|$)`).test(header));
if (section === undefined) throw new Error(`The codebook has no section for ${part.scenario}`);
const questions = section[1];
const items = [...readFileSync(join(resolve(codingArgument), partName), 'utf8').matchAll(/^# ITEM (\S+)$/gm)].map(match => match[1]);
const raw = readFileSync(resolve(answerArgument), 'utf8').trim().replace(/^```(?:json)?\n/, '').replace(/\n```$/, '');
let answer;
try { answer = JSON.parse(raw.slice(raw.indexOf('{'), raw.lastIndexOf('}') + 1)); } catch (error) { console.error(`not JSON: ${error.message}`); process.exit(1); }
const problems = [];
for (const item of items) {
  if (answer[item] === undefined) { problems.push(`${item}: missing`); continue; }
  for (const [question, allowed] of Object.entries(questions)) {
    const given = answer[item][question];
    if (given === undefined || typeof given.value !== 'string') problems.push(`${item} ${question}: missing`);
    else if (!allowed.includes(given.value)) problems.push(`${item} ${question}: "${given.value}" is not one of ${allowed.join(', ')}`);
    else if (typeof given.why !== 'string' || given.why.trim() === '') problems.push(`${item} ${question}: no reason`);
  }
}
for (const item of Object.keys(answer)) if (!items.includes(item)) problems.push(`${item}: not an item of ${partName}`);
if (problems.length > 0) { console.error(problems.join('\n')); process.exit(1); }
const stored = Object.fromEntries(items.map(item => [item, Object.fromEntries(Object.keys(questions).map(question => [question, { value: answer[item][question].value, why: answer[item][question].why }]))]));
mkdirSync(resolve(codesArgument), { recursive: true });
const name = `${coder}.${part.scenario}.${partName.replace(/^items-/, '').replace(/\.md$/, '').replace(`${part.scenario}-`, '')}.json`;
writeFileSync(join(resolve(codesArgument), name), JSON.stringify(stored, null, 1));
console.log(`${name}: ${items.length} items, ${Object.keys(questions).length} questions each`);

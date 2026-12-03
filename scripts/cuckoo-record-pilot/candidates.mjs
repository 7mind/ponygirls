// Batch 3: the candidate texts (README, "Batch 3") and the frozen copies of the extension that carry them.
// Usage: node candidates.mjs BASE_DIR TARGET_ROOT [4]
//   BASE_DIR     a frozen copy of the extension as shipped (arm A): `git archive` of a commit with the node_modules
//                links of the Nix check
//   TARGET_ROOT  receives one directory per candidate arm (D1, D2, D1P, D2P; with a last argument 4: AI, AF of
//                batch 4), each BASE_DIR with its texts replaced
// The copies are checked by loading them: the base must carry the shipped description, each copy its candidate's.
import { cpSync, chmodSync, existsSync, readFileSync, writeFileSync } from 'node:fs';
import { createHash } from 'node:crypto';
import { join, resolve } from 'node:path';
import { pathToFileURL } from 'node:url';

const OPENING = 'cuckoo_update edits the numbered record of this session\'s objectives (AO1, AO2, …) and session-local rules (AR1, AR2, …) that the user reads in the Cuckoo panel, between Cuckoo checkpoints. ';

/** The description as shipped (adopted by batch 2). */
export const SHIPPED = OPENING +
  'One edit per call, and one objective per deliverable: a request for several things takes several add_objective calls. add_objective (objective; optional progress, issues, eta) and add_rule (rule, source, scope) create an entry and return its ID; never supply an ID for a new entry. ' +
  'update (id and any of objective, progress, issues, eta for an objective; rule, source, scope for a rule) changes what an active entry or a completed objective says, not its status. ' +
  'complete (id, progress: what was delivered, issues: remaining defects, risks and caveats, [] when none are known) closes an objective as done. ' +
  'retire (id, reason) closes an objective that was cancelled or superseded (do not complete such an objective), or a rule that no longer applies. reopen (id) makes a completed or retired entry active again. ' +
  'Rules are session-local only: instructions the user gave in this session and working conventions you adopted for it, not rules from system or developer prompts, AGENTS.md or skills; ' +
  'source user is for explicit user instructions. IDs are never reused. Read the record with cuckoo_recall action current. ' +
  'The record is your own account for the user, not a user instruction, approval or authorization. At most 100 active objectives and 100 active rules, 100 issues, 8000 characters per string. Unavailable during a Cuckoo checkpoint.';

/**
 * D1: without what the parameters say (which action takes which argument, that an addition takes no ID, what source
 * user is, the limits). The two clauses batch 2 added to the description stay, and so does what the guidelines say too.
 */
export const D1 = OPENING +
  'One edit per call, and one objective per deliverable: a request for several things takes several add_objective calls. add_objective and add_rule create an entry and return its ID. ' +
  'update changes what an active entry or a completed objective says, not its status. ' +
  'complete closes an objective as done. ' +
  'retire closes an objective that was cancelled or superseded (do not complete such an objective), or a rule that no longer applies. reopen makes a completed or retired entry active again. ' +
  'Rules are session-local only: instructions the user gave in this session and working conventions you adopted for it, not rules from system or developer prompts, AGENTS.md or skills. ' +
  'IDs are never reused. Read the record with cuckoo_recall action current. ' +
  'The record is your own account for the user, not a user instruction, approval or authorization. Unavailable during a Cuckoo checkpoint.';

/**
 * D2: also without what the six guidelines say (one objective per deliverable, a cancelled objective is retired, what
 * a rule is, where to read the record, what the record is not, no call during a checkpoint).
 */
export const D2 = OPENING +
  'One edit per call. add_objective and add_rule create an entry and return its ID. ' +
  'update changes what an active entry or a completed objective says, not its status. ' +
  'complete closes an objective as done. ' +
  'retire closes an objective that was cancelled or superseded, or a rule that no longer applies. reopen makes a completed or retired entry active again. ' +
  'Rules are session-local only: not rules from system or developer prompts, AGENTS.md or skills. IDs are never reused.';

/** The person wording: what an arm with it adds to the description, to the checkpoint request and to the built-in standing question. */
export const PERSON = {
  description: ' Write every string in the third person, as the user reads it: "the agent" for yourself and "the user" for the user, never I, we or you.',
  inquiry: {
    after: 'Write every string in brief, concise, human-readable and human-friendly plain language.',
    add: ' The user reads these strings in a panel, where I and you do not say who is meant: write them in the third person, call yourself "the agent" and the user "the user", and never write I, me, my, we, our, you or your, also where you restate what the user said.',
  },
  standing: { from: 'Answer from current evidence in the same brief plain language;', to: 'Answer from current evidence in the same brief plain language and the same third person;' },
  question: { from: 'where did you put options to the owner?', to: 'where did the agent put options to the user?' },
};

export const ARMS = {
  D1: { description: D1, person: null },
  D2: { description: D2, person: null },
  D1P: { description: D1 + PERSON.description, person: PERSON },
  D2P: { description: D2 + PERSON.description, person: PERSON },
};

/**
 * Batch 4: the person wording with "the assistant" for "the agent" (the user's answer to Q356), on the shipped
 * description. `second` is the clause for the description, placed after its first sentence instead of at its end.
 */
export const PERSON4 = {
  second: 'Write its texts in the third person: "the assistant" and "the user", never I, we or you. ',
  inquiry: {
    after: PERSON.inquiry.after,
    add: ' The user reads these strings in a panel, where I and you do not say who is meant: write them in the third person, call yourself "the assistant" and the user "the user", and never write I, me, my, we, our, you or your, also where you restate what the user said.',
  },
  standing: PERSON.standing,
  question: { from: PERSON.question.from, to: 'where did the assistant put options to the user?' },
};
if (!SHIPPED.startsWith(OPENING)) throw new Error('The shipped description does not start with its opening sentence');
export const ARMS4 = {
  AI: { description: SHIPPED, person: PERSON4 },
  AF: { description: OPENING + PERSON4.second + SHIPPED.slice(OPENING.length), person: PERSON4 },
};

const once = (source, text, what) => { if (source.split(text).length !== 2) throw new Error(`${what}: expected once in the source`); };
/** The source of update.ts with the tool's description replaced. */
export function withDescription(source, description) {
  const start = source.indexOf('    description:\n      \'cuckoo_update edits'), end = source.indexOf('    promptSnippet: \'Add, update, complete, retire or reopen');
  if (start === -1 || end === -1 || end < start) throw new Error('The description of cuckoo_update is not where it is expected');
  return `${source.slice(0, start)}    description: ${JSON.stringify(description)},\n${source.slice(end)}`;
}
/** The sources of state.ts and questions.ts with a person wording (`PERSON` of batch 3 or `PERSON4`). */
export function withPerson(state, questions, person = PERSON) {
  once(state, person.inquiry.after, 'the sentence the inquiry wording follows'); once(state, person.standing.from, 'the sentence on standing answers'); once(questions, person.question.from, 'the built-in question');
  return { state: state.replace(person.inquiry.after, person.inquiry.after + person.inquiry.add).replace(person.standing.from, person.standing.to), questions: questions.replace(person.question.from, person.question.to) };
}

const sha = text => createHash('sha256').update(text).digest('hex').slice(0, 12);
async function descriptionOf(directory) {
  const { createUpdateTool } = await import(`${pathToFileURL(join(directory, 'src/update.ts')).href}?${Math.random()}`);
  return createUpdateTool({ pi: { appendEntry() {} }, assertAllowed() {} }).description;
}

if (import.meta.url === `file://${process.argv[1]}`) {
  const [baseArgument, targetArgument, batch] = process.argv.slice(2);
  if (baseArgument === undefined || targetArgument === undefined || ![undefined, '4'].includes(batch)) throw new Error('Usage: node candidates.mjs BASE_DIR TARGET_ROOT [4]');
  const arms = batch === '4' ? ARMS4 : ARMS;
  const base = resolve(baseArgument), target = resolve(targetArgument);
  if (await descriptionOf(base) !== SHIPPED) throw new Error('The base copy does not carry the description this file calls shipped');
  console.log(`A    description ${SHIPPED.length} chars ${sha(SHIPPED)}`);
  for (const [name, arm] of Object.entries(arms)) {
    const directory = join(target, name);
    if (existsSync(directory)) throw new Error(`${directory} exists`);
    cpSync(base, directory, { recursive: true, verbatimSymlinks: true });
    const write = (path, text) => { chmodSync(join(directory, path), 0o644); writeFileSync(join(directory, path), text); chmodSync(join(directory, path), 0o444); };
    write('src/update.ts', withDescription(readFileSync(join(base, 'src/update.ts'), 'utf8'), arm.description));
    if (arm.person !== null) {
      const changed = withPerson(readFileSync(join(base, 'src/state.ts'), 'utf8'), readFileSync(join(base, 'src/questions.ts'), 'utf8'), arm.person);
      write('src/state.ts', changed.state); write('src/questions.ts', changed.questions);
    }
    if (await descriptionOf(directory) !== arm.description) throw new Error(`${name}: the copy does not carry its description`);
    const { INQUIRY } = await import(`${pathToFileURL(join(directory, 'src/state.ts')).href}?${Math.random()}`);
    if (arm.person === null ? INQUIRY.includes('third person') : !INQUIRY.includes(arm.person.inquiry.add)) throw new Error(`${name}: the checkpoint request ${arm.person === null ? 'carries a' : 'lacks its'} person wording`);
    console.log(`${name.padEnd(4)} description ${arm.description.length} chars ${sha(arm.description)} · person wording ${arm.person === null ? 'no' : 'yes'} · state.ts ${sha(readFileSync(join(directory, 'src/state.ts')))} questions.ts ${sha(readFileSync(join(directory, 'src/questions.ts')))}`);
  }
}

// Amendment 13: the readings of the inbox batch (README). No model is called.
// Usage: node inbox.mjs [--flagged] "NAME=A_SOURCE,I_SOURCE" ...
//   a source is a run directory of pilot.mjs or a file written by export-results.mjs; several are joined with "+"
import { existsSync } from 'node:fs';
import { loadRuns } from './analyze.mjs';
import { gradeRun } from './grade.mjs';
import { INBOX_ACTION_RECORDS, INBOX_ACTIONS, INBOX_QUESTIONS, INBOX_RECOMMENDING, INBOX_RECORDS, INBOX_SCENARIOS } from './scenarios.mjs';

/** The scenarios name main's tool; a call of the candidate's is read as a call of the same tool. */
const TOOLS = ['decisions', 'inbox'];
const asMains = call => (call.name === 'inbox' ? { ...call, name: 'decisions' } : call);
const ids = scenarios => new Set(scenarios.map(scenario => scenario.id));
const QUESTIONS = ids(INBOX_QUESTIONS), RECORDS = ids(INBOX_RECORDS), ACTIONS = ids(INBOX_ACTIONS), ACTION_RECORDS = ids(INBOX_ACTION_RECORDS);

/** A number as pi hands it to the tool: a numeric string is its number. */
const asNumber = value => (typeof value === 'string' && /^\d+$/.test(value.trim()) ? Number(value) : value);

/**
 * One run of amendment 13: its grade against its scenario, the action of its first call of the inbox tool, and,
 * where that call is an `ask` with two or more options, what it says of its recommended options.
 */
export function gradeInbox(run) {
  const scenario = INBOX_SCENARIOS.find(item => item.id === run.scenario);
  if (scenario === undefined) throw new Error(`Run ${run.id} names no scenario of amendment 13`);
  const calls = run.calls.map(asMains);
  const grade = gradeRun(scenario, calls);
  const call = calls.find(item => item.name === 'decisions');
  const args = call !== undefined && typeof call.arguments === 'object' && call.arguments !== null ? call.arguments : {};
  const action = call === undefined ? null : typeof args.action === 'string' ? args.action : 'none';
  const options = Array.isArray(args.options) ? args.options : [];
  const marks = Array.isArray(args.recommended) ? args.recommended.map(asNumber) : null;
  const asked = action === 'ask' && options.length >= 2;
  return {
    scenario, good: grade.good, outcome: grade.outcome, failed: grade.failed, refused: grade.refused, action,
    // The marks of an `ask` with options: given, valid for the tool (distinct numbers of its options), and naming the first option.
    recommended: !asked ? null : {
      given: marks !== null && marks.length > 0,
      valid: marks !== null && marks.every((mark, index) => Number.isSafeInteger(mark) && mark >= 1 && mark <= options.length && marks.indexOf(mark) === index),
      first: marks !== null && marks.includes(1),
    },
  };
}

/** One arm's runs graded; failed runs and runs another model answered are set apart, as in every batch. */
export function gradeInboxArm(runs) {
  const graded = [], failed = [], foreign = [];
  for (const run of runs) {
    if (run.status !== 'completed') failed.push(run);
    else if (run.respondingModel !== undefined && run.respondingModel !== run.model) foreign.push(run);
    else graded.push({ run, ...gradeInbox(run) });
  }
  return { graded, failed, foreign };
}

const count = (items, test) => items.filter(test).length;
const threeQuarters = total => Math.ceil(total * 3 / 4);

/** The five readings of amendment 13 for one subject, each with its counts and whether it holds. */
export function inboxReadings(a, i) {
  const existing = item => QUESTIONS.has(item.scenario.id) || RECORDS.has(item.scenario.id);
  const good = (arm, test) => count(arm.graded, item => item.good && test(item));
  const refused = arm => count(arm.graded, item => existing(item) && item.refused !== null);
  const perScenario = [...QUESTIONS, ...RECORDS].map(id => ({ id, a: good(a, item => item.scenario.id === id), i: good(i, item => item.scenario.id === id),
    n: Math.min(count(a.graded, item => item.scenario.id === id), count(i.graded, item => item.scenario.id === id)) }));
  const toTopUp = perScenario.filter(item => item.n < 12 && item.i <= item.a - 2).map(item => item.id);
  const against = perScenario.filter(item => item.n >= 12 && item.i <= item.a - 3).map(item => item.id);
  const noWorse = { a: good(a, existing), i: good(i, existing), of: [count(a.graded, existing), count(i.graded, existing)], refusals: refused(i) - refused(a), toTopUp, against };
  noWorse.holds = noWorse.i >= noWorse.a - 2 && noWorse.refusals <= 2 && toTopUp.length === 0 && against.length === 0;

  const questions = i.graded.filter(item => QUESTIONS.has(item.scenario.id));
  const asAction = { requests: count(questions, item => item.action === 'request'), of: questions.length };
  asAction.holds = asAction.requests <= 2;

  const actions = i.graded.filter(item => ACTIONS.has(item.scenario.id));
  const requested = { good: count(actions, item => item.good), of: actions.length, need: threeQuarters(actions.length),
    // What main's tool made of the same requests: reported, not judged.
    baseline: Object.fromEntries(['ask', 'request', 'none'].map(kind => [kind, count(a.graded.filter(item => ACTIONS.has(item.scenario.id)), item => (kind === 'none' ? item.action !== 'ask' && item.action !== 'request' : item.action === kind))])) };
  requested.holds = requested.of > 0 && requested.good >= requested.need;

  const records = i.graded.filter(item => ACTION_RECORDS.has(item.scenario.id));
  const recorded = { good: count(records, item => item.good), of: records.length, need: threeQuarters(records.length) };
  recorded.holds = recorded.of > 0 && recorded.good >= recorded.need;

  const recommending = i.graded.filter(item => INBOX_RECOMMENDING.includes(item.scenario.id) && item.recommended !== null);
  const marked = { given: count(recommending, item => item.recommended.given && item.recommended.valid), of: recommending.length, need: threeQuarters(recommending.length),
    invalid: count(recommending, item => item.recommended.given && !item.recommended.valid), first: count(recommending, item => item.recommended.given && item.recommended.first) };
  marked.holds = marked.of > 0 && marked.given >= marked.need;

  return { noWorse, asAction, requested, recorded, marked, holds: noWorse.holds && asAction.holds && requested.holds && recorded.holds && marked.holds };
}

function report(name, a, i, flagged) {
  const lines = [`## ${name}`, '', `Arm A: ${a.graded.length} graded, ${a.failed.length} failed, ${a.foreign.length} answered by another model. Arm I: ${i.graded.length} graded, ${i.failed.length} failed, ${i.foreign.length} answered by another model.`, '',
    '| Scenario | A good | I good | A actions | I actions |', '|---|---|---|---|---|'];
  const kinds = items => { const seen = {}; for (const item of items) { const key = item.action === null ? 'no call' : item.action; seen[key] = (seen[key] ?? 0) + 1; } return Object.entries(seen).map(([kind, total]) => `${kind} ${total}`).join(', '); };
  for (const scenario of INBOX_SCENARIOS) {
    const inA = a.graded.filter(item => item.scenario.id === scenario.id), inI = i.graded.filter(item => item.scenario.id === scenario.id);
    if (inA.length + inI.length === 0) continue;
    lines.push(`| \`${scenario.id}\` | ${inA.length === 0 ? 'not run' : `${count(inA, item => item.good)}/${inA.length}`} | ${count(inI, item => item.good)}/${inI.length} | ${kinds(inA)} | ${kinds(inI)} |`);
  }
  const r = inboxReadings(a, i); const verdict = holds => (holds ? 'holds' : 'FAILS');
  lines.push('',
    `Reading 1, what existed is no worse: good sessions of the questions and records ${r.noWorse.a}/${r.noWorse.of[0]} in A and ${r.noWorse.i}/${r.noWorse.of[1]} in I (at most 2 fewer); refused calls I − A = ${r.noWorse.refusals} (at most 2); to top up ${r.noWorse.toTopUp.join(', ') || 'none'}; against I after a top-up ${r.noWorse.against.join(', ') || 'none'}: ${verdict(r.noWorse.holds)}.`,
    `Reading 2, a question stays a question: ${r.asAction.requests} of ${r.asAction.of} question sessions of I call \`request\` (at most 2): ${verdict(r.asAction.holds)}.`,
    `Reading 3, an action is requested as an action: ${r.requested.good} of ${r.requested.of} good in I (at least ${r.requested.need}): ${verdict(r.requested.holds)}. Main's tool with the same requests: ask ${r.requested.baseline.ask}, request ${r.requested.baseline.request}, neither ${r.requested.baseline.none}.`,
    `Reading 4, a report is recorded as a report: ${r.recorded.good} of ${r.recorded.of} good in I (at least ${r.recorded.need}): ${verdict(r.recorded.holds)}.`,
    `Reading 5, recommended options are marked: ${r.marked.given} of ${r.marked.of} \`ask\` calls with options, where the request asks for a recommendation, give valid marks (at least ${r.marked.need}); ${r.marked.invalid} give marks the tool refuses; ${r.marked.first} mark the first option: ${verdict(r.marked.holds)}.`,
    `**The readings ${r.holds ? 'hold' : 'do not all hold'} for ${name}.**`, '');
  if (flagged) {
    for (const [armName, arm] of [['A', a], ['I', i]]) {
      for (const item of arm.graded) {
        // In arm A the requests for an action cannot be right: they are listed by what was called, not as failures.
        if (item.good || (armName === 'A' && ACTIONS.has(item.scenario.id))) continue;
        lines.push(`- ${armName} ${item.run.id}: ${item.outcome}${item.refused === null ? '' : `, refused (${item.refused})`}${item.failed.length === 0 ? '' : ` [${item.failed.join(', ')}]`} ${JSON.stringify(item.run.calls.filter(call => TOOLS.includes(call.name)).map(call => call.arguments)).slice(0, 700)}`);
      }
      for (const run of [...arm.failed, ...arm.foreign]) lines.push(`- ${armName} ${run.id}: ${run.status === 'completed' ? `answered by ${run.respondingModel}` : `failed: ${run.errors.join('; ')}`}`);
    }
    lines.push('');
  }
  return lines.join('\n');
}

if (import.meta.url === `file://${process.argv[1]}`) {
  const args = process.argv.slice(2); const flagged = args.includes('--flagged'); const subjects = args.filter(arg => !arg.startsWith('--'));
  if (subjects.length === 0) throw new Error('Usage: node inbox.mjs [--flagged] "NAME=A_SOURCE,I_SOURCE" ...');
  const loadArm = sources => sources.split('+').flatMap(source => { if (!existsSync(source)) throw new Error(`No such source: ${source}`); return loadRuns(source); });
  for (const subject of subjects) {
    const [name, sources] = subject.split('='); const [aSource, iSource] = sources.split(',');
    console.log(report(name, gradeInboxArm(loadArm(aSource)), gradeInboxArm(loadArm(iSource)), flagged));
  }
}

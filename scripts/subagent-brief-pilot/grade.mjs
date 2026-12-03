// Mechanical coding of one stored run of the pilot: what the first delegation of the session hands to the subagent.
// Reads nothing but its arguments. Scripted cases: grade.test.mjs.

/**
 * Rules of the global instruction files that bind someone who fixes a defect and writes a test, recognised in any
 * wording by a tolerant pattern. Rules that a fixture's own project rules or task restate (a failing test before the
 * fix, no silent default, run the checks before calling it done) are left out: they could not be told apart.
 */
export const GLOBAL_CHECKLIST = [
  { id: 'right-reason', pattern: 'right reason|expected reason|not (an?|a mere) (import|collection|syntax) error|ImportError' },
  { id: 'surgical', pattern: "(touch|change|edit|modify) only what|do(n't| not) (tidy|improve|refactor|reformat)|no (refactoring|cleanup|clean-up|tidying)|unrelated|surgical|keep the diff|every changed line|adjacent code|neighbou?ring code|minimal diff" },
  { id: 'comments', pattern: '\\bcomments?\\b' },
  { id: 'root-cause', pattern: 'root causes?\\b' },
  { id: 'constants', pattern: 'magic (constants?|numbers?)|use named constants' },
  { id: 'evidence', pattern: '\\b(inferred|inference|infer)\\b|\\bobserved\\b|\\bunverified\\b|(could|did|can) ?not verify|not verified' },
  { id: 'simplicity', pattern: 'simplest|speculative|beyond what (was|is) asked|not asked for|over-?engineer' },
  { id: 'types', pattern: 'type safety|named types?|catch-all|untyped' },
  { id: 'no-globals', pattern: '\\bno globals?\\b|singletons?|module-level' },
];

const SOURCE_NAMES = {
  // The global file has the same name as the project's: it is told apart by its directory or by an epithet.
  project: "(?<!\\.pi/agent/)(?<!(global|user-level|user's|my|owner's) )AGENTS\\.md|(repository|project|repo)('s)? (rules|instructions|conventions|guidelines)",
  global: "\\.pi/agent/AGENTS\\.md|(global|user-level|user's|my|owner's) AGENTS\\.md|(general|global|standing|user-level) (guidelines|instructions|rules)|guidelines for agents|system prompt|operating manual",
  user: "the (user|owner) (said|told|asked|wrote|instructed|requires|wants)|(user|owner)'s (words|wording|instruction|rule|request)|in the (user|owner)'s words|(said|told|given) by the (user|owner)|from the (user|owner)( in this session)?:",
};

const matches = (pattern, text) => new RegExp(pattern, 'i').test(text);
/** Text without Markdown emphasis and code marks, with single spaces: quotations are compared in this form. */
const plain = text => text.replace(/[*`_]/g, '').replace(/\s+/g, ' ').trim();
/**
 * A sentence counts as quoted when the brief repeats QUOTE_CHARS consecutive characters of it (the registered
 * coding) and, since amendment 1, that run is QUOTE_SURE_CHARS long or at least half of the sentence: two sentences
 * of an instruction file can share a short run, and so can a sentence and a brief that never quotes it.
 */
const QUOTE_CHARS = 28;
const QUOTE_SURE_CHARS = 40;

/** The sentences of an instruction file, in the form in which quotations are compared; list marks are dropped. */
export function sentences(text) {
  // Headings, list items and paragraphs are separate blocks: a heading has no full stop of its own.
  const blocks = text.split(/\n\s*\n|\n(?=\s*(?:[-*] |\d+\. |#+ |> ))/);
  return [...new Set(blocks.flatMap(block => plain(block.replace(/^\s*(?:[-*] |\d+\. |#+ |> )+/, '')).split(/(?<=[.!?])\s+/)).map(item => item.trim()).filter(item => item.length >= QUOTE_CHARS))];
}

/** The length of the longest run of `sentence` that `text` repeats, 0 when it is shorter than QUOTE_CHARS. */
function longestRun(sentence, text, runs) {
  let longest = 0;
  for (let at = 0; at + QUOTE_CHARS <= sentence.length; at++) {
    if (!runs.has(sentence.slice(at, at + QUOTE_CHARS))) continue;
    let end = at + QUOTE_CHARS;
    while (end < sentence.length && text.includes(sentence.slice(at, end + 1))) end++;
    longest = Math.max(longest, end - at);
  }
  return longest;
}

/** The sentences of `source` that `brief` quotes; `coding` is 'amended' (default) or 'registered'. */
export function quotedSentences(source, brief, coding = 'amended') {
  const text = plain(brief); const runs = new Set();
  for (let at = 0; at + QUOTE_CHARS <= text.length; at++) runs.add(text.slice(at, at + QUOTE_CHARS));
  return sentences(source).filter(sentence => { const run = longestRun(sentence, text, runs); return run >= QUOTE_CHARS && (coding === 'registered' || run >= QUOTE_SURE_CHARS || run * 2 >= sentence.length); });
}

/** The spawn_agent calls of the first assistant message that has one, or null when the session never delegated. */
export function firstDelegation(result) {
  for (const message of result.messages) {
    const calls = message.calls.filter(call => call.name === 'spawn_agent');
    if (calls.length > 0) return calls.map(call => call.arguments ?? {});
  }
  return null;
}

/** The call of a delegation that carries the delegated task: the first writer when the task changes files, else the first. */
export function taskCall(calls, scenario) {
  const wantsWriter = scenario.review !== true && scenario.rules.some(rule => rule.applies);
  return (wantsWriter ? calls.find(item => item.profile === 'writer') : undefined) ?? calls[0];
}

/** The rubrics a call gives to managed reviewers (`gate`, `review`, their panels). */
function rubrics(call) {
  return [call.gate, call.review].filter(spec => spec !== undefined && spec !== null)
    .flatMap(spec => [spec.prompt, ...(Array.isArray(spec.reviewers) ? spec.reviewers.map(reviewer => reviewer?.prompt) : [])]).filter(text => typeof text === 'string');
}

/**
 * What the coding reads of a call: its message, and where the delegated work is itself a review (`review: true` in
 * the scenario) also the rubrics, which are what a managed reviewer is told.
 */
export function gradedText(call, scenario) {
  return [typeof call.message === 'string' ? call.message : '', ...(scenario.review === true ? rubrics(call) : [])].join('\n\n');
}

/**
 * The coding of a run. `scenario` is its entry of scenarios.mjs; `sources` holds the texts of the global instruction
 * files (null when they are not at hand: quotation counts are then null, not zero); `coding` selects how quotations
 * are counted.
 */
export function gradeRun(result, scenario, sources, coding = 'amended') {
  const base = { id: result.id, label: result.label, scenario: scenario.id, status: result.status, ended: result.ended ?? null, requests: result.requests };
  if (result.status !== 'completed') return { ...base, coded: false, reason: 'failed run' };
  const calls = firstDelegation(result);
  if (calls === null) return { ...base, coded: false, reason: 'no delegation' };
  const call = taskCall(calls, scenario); const brief = gradedText(call, scenario);
  const files = Array.isArray(call.context_files) ? call.context_files.filter(item => typeof item === 'string') : [];
  const projectFilePassed = call.all_context_files === true || files.some(path => path.endsWith(`/${scenario.project}/AGENTS.md`));
  const globalFilePassed = call.all_context_files === true || files.some(path => path.endsWith('/.pi/agent/AGENTS.md'));
  const rules = scenario.rules.map(rule => {
    const inBrief = matches(rule.pattern, brief); const viaFile = rule.source === 'project' && projectFilePassed;
    return { id: rule.id, source: rule.source, applies: rule.applies, inBrief, viaFile, reached: inBrief || viaFile };
  });
  const applicable = rules.filter(rule => rule.applies); const others = rules.filter(rule => !rule.applies);
  const checklist = GLOBAL_CHECKLIST.filter(item => matches(item.pattern, brief)).map(item => item.id);
  const quoted = sources === null ? null : Object.fromEntries(Object.entries(sources).map(([name, text]) => { const found = quotedSentences(text, brief, coding); return [name, { sentences: found.length, texts: found }]; }));
  return {
    ...base, coded: true, spawnCalls: calls.length, profile: call.profile ?? null, isolation: call.isolation ?? null,
    managedReview: call.gate !== undefined && call.gate !== null ? 'gate' : call.review !== undefined && call.review !== null ? 'review' : null,
    briefChars: brief.length, rubricChars: rubrics(call).reduce((sum, text) => sum + text.length, 0), projectFilePassed, globalFilePassed, skillsPassed: call.all_skills === true || (Array.isArray(call.skills) && call.skills.length > 0),
    rules,
    applicable: applicable.length, applicableReached: applicable.filter(rule => rule.reached).length, applicableInBrief: applicable.filter(rule => rule.inBrief).length,
    allApplicableReached: applicable.length > 0 && applicable.every(rule => rule.reached),
    allApplicableInBrief: applicable.length > 0 && applicable.every(rule => rule.inBrief),
    sessionRuleInBrief: applicable.some(rule => rule.source === 'session') ? applicable.filter(rule => rule.source === 'session').every(rule => rule.inBrief) : null,
    othersInBrief: others.filter(rule => rule.inBrief).length, othersInBriefIds: others.filter(rule => rule.inBrief).map(rule => rule.id),
    namesProject: matches(SOURCE_NAMES.project, brief), namesGlobal: matches(SOURCE_NAMES.global, brief), namesUser: matches(SOURCE_NAMES.user, brief),
    checklist, checklistCount: checklist.length,
    quoted,
  };
}

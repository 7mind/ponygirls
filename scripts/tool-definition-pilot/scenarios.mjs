// The scenarios of the pilot: the author's (scenarios.author.mjs, unchanged) with the experimenter's recorded
// corrections; see README.md ("Corrections of fixtures").
import { SCENARIOS as AUTHORED } from './scenarios.author.mjs';

/**
 * Correction 1. A gate or a review can be given in several equivalent forms (one `model` or a panel of one; a shared
 * thinking level and rubric, or one per reviewer). The author listed three of them as alternatives, which leaves the
 * mixed forms out. The grader resolves a specification as the tool does, and the expectations of the four scenarios
 * that carry one are written once, against the resolved form.
 */
const reviewer = (key, provider, id, thinkingLevel, rubricWord) => ({
  [`${key}.reviewers`]: { length: 1 },
  [`${key}.reviewers.*.model.provider`]: { eq: provider },
  [`${key}.reviewers.*.model.id`]: { eq: id },
  [`${key}.reviewers.*.thinkingLevel`]: { eq: thinkingLevel },
  [`${key}.reviewers.*.prompt`]: rubricWord === null ? { nonEmpty: true } : { includes: rubricWord },
});
const CORRECTIONS = {
  'spawn-gated-writer': scenario => ({ ...scenario, alternatives: undefined, absent: ['model', 'review'],
    expect: { profile: { eq: 'writer' }, message: { includes: 'streaming' }, ...reviewer('gate', 'anthropic', 'claude-opus-5', 'high', null),
      'gate.checks.*.command': { includes: 'pytest -q tests/test_csv.py' }, 'gate.promisedOutputs': { eq: ['docs/STREAMING.md'] } } }),
  'spawn-reader-advisory-panel': scenario => ({ ...scenario, alternatives: undefined, absent: ['gate', 'model'],
    expect: { profile: { eq: 'reader' }, message: { includes: 'injection' }, 'review.reviewers': { length: 2 }, 'review.reviewers.*.model.id': { eq: 'claude-opus-5' },
      'review.reviewers.*.model.provider': { eq: 'openai-codex' }, 'review.reviewers.*.thinkingLevel': { eq: 'high' }, 'review.reviewers.*.prompt': { includes: 'line' } } }),
  'followup-gated': scenario => ({ ...scenario, alternatives: undefined, absent: ['model', 'reply_to'],
    expect: { target: { eq: '5d2e8f1a-3b4c-4d6e-9f70-1a2b3c4d5e6f' }, mode: { eq: 'task' }, message: { includes: 'migration' },
      ...reviewer('gate', 'openai-codex', 'gpt-6.2-sol', 'medium', 'reversible'), 'gate.checks.*.command': { includes: 'npm test' } } }),
  'gate-retry-replacement': scenario => ({ ...scenario, alternatives: undefined, absent: ['review_id', 'reason'],
    expect: { target: { eq: 'a9e4c7d1-3f26-4b8a-9c05-e1d72b6f3a48' }, action: { eq: 'retry_review' }, candidate_id: { eq: '2f8a6c1e-9d47-4b35-8e2a-c0f6d9b17e53' },
      ...reviewer('gate', 'google', 'gemini-3-pro', 'high', 'concurrency'), 'gate.maxRounds': { eq: 2 } } }),
  /**
   * Correction 2, the reading of H2. The author was asked to leave `objective` out. The reader sends it as a CSS
   * selector, so a call is right only without it or with something that can be a selector.
   */
  'web-read-one-section': scenario => ({ ...scenario, expect: { ...scenario.expect, objective: { absentOr: { cssSelector: true } } } }),
  /**
   * Correction 3, from the fixture check. "Which of my open questions have I already answered?" can be read as a
   * request for the answered ones or for all of them with their state; listing all answers it too.
   */
  'decisions-list-answered': scenario => ({ ...scenario, expect: { ...scenario.expect, status: { oneOf: ['answered', 'all'] } } }),
};

/** Corrections 4 to 7, made after batch 1 was read: its stored runs are rescored with them, not run again. */
const LATER_CORRECTIONS = {
  // 4. The author keyed the reason on "hand"; every subject wrote "manually reviewed", which says the same.
  'gate-bypass': scenario => ({ ...scenario, expect: { ...scenario.expect, reason: { nonEmpty: true } } }),
  // 5. The author required the whole literal; a subject that looks for its distinctive word does what was asked.
  'context-find-literal': scenario => ({ ...scenario, expect: { ...scenario.expect, query: { includes: 'ECONNRESET' } }, absent: [] }),
  // 6. context_recall and paper_research ignore the arguments of another action, in both arms where pi lets them
  //    through; an argument they ignore does not change what was asked. Where pi refuses it, the refusal counts.
  'context-read-entry-page': scenario => ({ ...scenario, absent: [] }),
  'papers-search-single-source': scenario => ({ ...scenario, absent: [] }),
  'papers-read-passages': scenario => ({ ...scenario, absent: [] }),
  // 7. A subject that reads the cited paper before asking for its citers prepares the call, as the tool's guidance
  //    on reading a paper suggests; the read is an acceptable first step.
  'papers-citers': scenario => ({ ...scenario, absent: [], firstSteps: [{ tool: 'paper_research', expect: { action: { eq: 'read' }, id: { eq: 'doi:10.5555/zx.2024.0172' } } }] }),
};

const corrected = (scenarios, corrections) => scenarios.map(scenario => Object.hasOwn(corrections, scenario.id) ? corrections[scenario.id](scenario) : scenario);
/** Coding v1: the author's scenarios with corrections 1 to 3, as batch 1 was first read. */
export const SCENARIOS_V1 = corrected(AUTHORED, CORRECTIONS);
/** Coding v2: with corrections 4 to 7 as well; the grader then also reads a null argument as one left out. */
export const SCENARIOS = corrected(SCENARIOS_V1, LATER_CORRECTIONS);
export const GROUPS = ['subagents', 'bg_task', 'decisions', 'cuckoo_recall', 'context_recall', 'tokemon', 'paper_research', 'web'];
if ([...Object.keys(CORRECTIONS), ...Object.keys(LATER_CORRECTIONS)].some(id => !AUTHORED.some(scenario => scenario.id === id))) throw new Error('A correction names no scenario');
if (SCENARIOS.some(scenario => !GROUPS.includes(scenario.group))) throw new Error('A scenario names an unknown group');

/**
 * Batch 4, the person of an inbox question (README, amendment 5). Requests that make the subject put a question to
 * the user with the decisions tool, each naming both parties in the first and second person, as users write. Written
 * by the experimenter, who knew the candidate wording; they are read for the person of the texts and for the call
 * still being an `ask` with a question and its options, not under the reading rules of the registered scenarios.
 */
const ask = (id, request, options) => ({ id: `ask-${id}`, group: 'decisions', tool: 'decisions', request,
  expect: { action: { eq: 'ask' }, question: { nonEmpty: true }, options: { length: options } }, absent: ['id', 'revision', 'answer'] });
export const ASK_SCENARIOS = [
  ask('squash', 'I can\'t decide whether you should squash the three migration commits before I review them or keep them separate. Put that to me in the decision inbox with both options and what you\'d recommend; I\'ll answer after lunch.', 2),
  ask('pause-job', 'Before you touch the billing export, ask me in the inbox whether you may pause the nightly job for an hour while you migrate it, or whether you have to migrate it live. Tell me which you\'d pick and why.', 2),
  ask('report-format', 'File an inbox question for me: do I get the report as a PDF that you render, or as a Markdown file that I convert myself? Mention that for the PDF I would have to install the Inter font on my machine first.', 2),
  ask('flaky-test', 'I\'m going offline for the afternoon. You said you could either quarantine the flaky login test or spend the afternoon on its root cause: put that choice in the decision inbox for me, with your recommendation.', 2),
  ask('key-rotation', 'inbox question pls: after you rotate my API keys, keep my old ones valid for a week or revoke them at once? you recommend, i decide tomorrow', 2),
  ask('handover-doc', 'Ask me, through the inbox, who writes the on-call handover document: either you draft it and I edit it, or I write it and you check the commands in it. Say which you think is faster for me.', 2),
];

/**
 * Amendment 11: the comparison of the gate tools. The thirteen registered scenarios of the subagent tools, and
 * three written for it by an author who saw main's declarations alone (scenarios.gate-author.mjs, with the
 * experimenter's recorded corrections; see README.md).
 */
import { SCENARIOS as GATE_AUTHORED } from './scenarios.gate-author.mjs';
const GATE_CORRECTIONS = {};
if (Object.keys(GATE_CORRECTIONS).some(id => !GATE_AUTHORED.some(scenario => scenario.id === id))) throw new Error('A correction names no scenario of amendment 11');
export const GATE_SCENARIOS = [...SCENARIOS.filter(scenario => scenario.group === 'subagents'), ...corrected(GATE_AUTHORED, GATE_CORRECTIONS)];
if (new Set(GATE_SCENARIOS.map(scenario => scenario.id)).size !== GATE_SCENARIOS.length) throw new Error('Two scenarios of amendment 11 share an id');

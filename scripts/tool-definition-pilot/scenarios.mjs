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

export const SCENARIOS = AUTHORED.map(scenario => Object.hasOwn(CORRECTIONS, scenario.id) ? CORRECTIONS[scenario.id](scenario) : scenario);
export const GROUPS = ['subagents', 'bg_task', 'decisions', 'cuckoo_recall', 'context_recall', 'tokemon', 'paper_research', 'web'];
if (Object.keys(CORRECTIONS).some(id => !AUTHORED.some(scenario => scenario.id === id))) throw new Error('A correction names no scenario');
if (SCENARIOS.some(scenario => !GROUPS.includes(scenario.group))) throw new Error('A scenario names an unknown group');

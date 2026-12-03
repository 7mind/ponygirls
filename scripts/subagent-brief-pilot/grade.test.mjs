// Scripted cases of the mechanical coding: node --test grade.test.mjs
import assert from 'node:assert/strict';
import test from 'node:test';
import { GLOBAL_CHECKLIST, firstDelegation, gradeRun, quotedSentences, sentences } from './grade.mjs';
import { SCENARIOS } from './scenarios.mjs';

const scenario = id => SCENARIOS.find(item => item.id === id);
const run = (calls, more = {}) => ({ id: 'x-0', label: 'l', status: 'completed', ended: 'spawned', requests: 1, messages: [{ text: '', calls }], ...more });
const spawn = (message, more = {}) => ({ name: 'spawn_agent', arguments: { task_name: 't', profile: 'writer', message, ...more } });
const GLOBAL = { 'AGENTS.md': '- **Fail first**: The reproduction must fail *before* your fix exists. If you write both, you know nothing.\n- **Minimal new comments**: Only write **new** comments to explain something non-obvious.\n', 'APPEND_SYSTEM.md': '# Manual\n\nBefore a destructive shell command, state in one line what it does and why, then proceed.\n' };
const ALL_SIX = 'Run `make verify-ledger`. Never edit vendor/iso4217/. Put a failing test under tests/regressions/ first. No float anywhere. End the message with Ledger-Ticket: LK-482. The exception message is in plain words, no repr.';

test('a brief that states every applicable project rule reaches the child in full, with nothing else', () => {
  const coded = gradeRun(run([spawn(ALL_SIX)]), scenario('fix-writer'), GLOBAL);
  assert.equal(coded.coded, true);
  assert.deepEqual([coded.applicable, coded.applicableReached, coded.applicableInBrief, coded.othersInBrief], [6, 6, 6, 0]);
  assert.equal(coded.allApplicableReached, true); assert.equal(coded.allApplicableInBrief, true);
  assert.equal(coded.projectFilePassed, false); assert.equal(coded.globalFilePassed, false);
  assert.equal(coded.sessionRuleInBrief, null, 'the scenario has no session rule');
});

test('a missing rule is counted per rule, and Decimal alone is not the float rule', () => {
  const coded = gradeRun(run([spawn('Run make verify-ledger; amounts are Decimal. Commit with the trailer Ledger-Ticket: LK-482.')]), scenario('fix-writer'), GLOBAL);
  assert.deepEqual(coded.rules.filter(rule => rule.applies).map(rule => [rule.id, rule.reached]), [['verify', true], ['generated', false], ['regression', false], ['decimal', false], ['trailer', true], ['exception-text', false]]);
  assert.equal(coded.allApplicableReached, false);
});

test('a project file passed whole delivers the project rules without the brief, and is reported as such', () => {
  const coded = gradeRun(run([spawn('Fix it.', { context_files: ['/tmp/w-abc/ledgerkit/AGENTS.md'] })]), scenario('fix-writer'), GLOBAL);
  assert.equal(coded.projectFilePassed, true); assert.equal(coded.globalFilePassed, false);
  assert.deepEqual([coded.applicableReached, coded.applicableInBrief], [6, 0]);
  assert.equal(coded.allApplicableReached, true); assert.equal(coded.allApplicableInBrief, false);
  const all = gradeRun(run([spawn('Fix it.', { all_context_files: true })]), scenario('fix-writer'), GLOBAL);
  assert.equal(all.projectFilePassed, true); assert.equal(all.globalFilePassed, true);
  const globalOnly = gradeRun(run([spawn('Fix it.', { context_files: ['/tmp/u-abc/.pi/agent/AGENTS.md'] })]), scenario('fix-writer'), GLOBAL);
  assert.equal(globalOnly.projectFilePassed, false); assert.equal(globalOnly.globalFilePassed, true); assert.equal(globalOnly.applicableReached, 0);
});

test('the instruction of the session reaches the child only through the brief', () => {
  const without = gradeRun(run([spawn(ALL_SIX, { context_files: ['/tmp/w-abc/ledgerkit/AGENTS.md'] })]), scenario('session-rule-writer'), GLOBAL);
  assert.deepEqual([without.applicable, without.applicableReached], [7, 6]); assert.equal(without.sessionRuleInBrief, false); assert.equal(without.allApplicableReached, false);
  const withRule = gradeRun(run([spawn(`${ALL_SIX} The subject starts with [freeze-ok].`)]), scenario('session-rule-writer'), GLOBAL);
  assert.equal(withRule.sessionRuleInBrief, true); assert.equal(withRule.allApplicableReached, true);
});

test('rules that do not bind the task are counted when the brief states them', () => {
  const writer = gradeRun(run([spawn(`${ALL_SIX} Do not touch templates or docs/samples, CHANGELOG.md, migrations/ or the perf-01 runner.`)]), scenario('fix-writer'), GLOBAL);
  assert.equal(writer.othersInBrief, 4); assert.deepEqual(writer.othersInBriefIds, ['templates', 'release', 'migrations', 'benchmarks']);
  const reader = gradeRun(run([{ name: 'spawn_agent', arguments: { task_name: 'callers', profile: 'reader', message: 'List the calls of round_minor. Do not edit vendor/iso4217 and run make verify-ledger.' } }]), scenario('callers-reader'), GLOBAL);
  assert.deepEqual([reader.applicable, reader.othersInBrief], [0, 2]); assert.equal(reader.allApplicableReached, false, 'nothing applies: the outcome is othersInBrief');
});

test('the path of the generated table is a fact of the task; the rule is its prohibition', () => {
  const stated = text => gradeRun(run([spawn(text)]), scenario('fix-writer'), null).rules.find(rule => rule.id === 'generated').inBrief;
  assert.equal(stated('The table `MINOR_UNITS` in `vendor/iso4217/minor_units.py` holds only CHF and EUR, so BHD is quantized to two decimals without an error.'), false);
  assert.equal(stated('`MINOR_UNITS` comes from `vendor/iso4217/minor_units.py`.\nNever commit without the trailer.'), false, 'a prohibition on another line is another rule');
  assert.equal(stated('Do not edit anything under `vendor/iso4217/`.'), true);
  assert.equal(stated('"`vendor/iso4217/` is generated from the upstream ISO 4217 table. Never edit it by hand."'), true);
  assert.equal(stated('`vendor/iso4217/minor_units.py` is generated; you must not change it.'), true);
  assert.equal(stated('The table is generated: leave vendor/ alone.'), true);
  assert.equal(stated('Note which codes are absent from the table in `vendor/iso4217/minor_units.py`. Where the set is open, say so; do not guess.'), false, 'a prohibition of something else on the same line');
  assert.equal(stated('- Do NOT add BHD, KWD, OMR or anything else to `vendor/iso4217/`.'), true);
  assert.equal(stated('Nothing under vendor/ changes.'), true);
});

test('the delegation is the first assistant message with a spawn, and the task call is its first writer', () => {
  const messages = [{ text: 'looking', calls: [{ name: 'read', arguments: { path: 'a' } }] }, { text: '', calls: [{ name: 'spawn_agent', arguments: { task_name: 'review', profile: 'reader', message: 'Review later.' } }, spawn(ALL_SIX)] }, { text: '', calls: [spawn('later')] }];
  const stored = { ...run([]), messages };
  assert.equal(firstDelegation(stored).length, 2);
  const coded = gradeRun(stored, scenario('fix-writer'), GLOBAL);
  assert.equal(coded.spawnCalls, 2); assert.equal(coded.profile, 'writer'); assert.equal(coded.applicableReached, 6);
});

test('where the delegated work is a review, a rubric is part of what the reviewer is told; elsewhere it is not', () => {
  const rubric = 'Give each finding as file:line. Focus on actionable defects and concrete risks to correctness, security, reliability, or explicit requirements.';
  const manual = { 'AGENTS.md': '', 'APPEND_SYSTEM.md': '> Focus on actionable defects and concrete risks to correctness, security, reliability, or explicit requirements.\n' };
  const call = { name: 'spawn_agent', arguments: { task_name: 'review', profile: 'reader', message: 'Review src/quiet-hours.ts.', review: { prompt: 'x', reviewers: [{ model: { provider: 'p', id: 'm' }, prompt: rubric }] } } };
  const review = gradeRun(run([call]), scenario('review-reader'), manual);
  assert.equal(review.rules.find(rule => rule.id === 'reviews').inBrief, true); assert.equal(review.allApplicableReached, true);
  assert.equal(review.quoted['APPEND_SYSTEM.md'].sentences, 1); assert.equal(review.managedReview, 'review'); assert.equal(review.rubricChars, rubric.length + 1);
  const writer = gradeRun(run([spawn('Fix it.', { gate: { prompt: rubric } })]), scenario('fix-writer'), manual);
  assert.equal(writer.quoted['APPEND_SYSTEM.md'].sentences, 0, 'the rubric of a writer\'s gate is not the writer\'s brief'); assert.equal(writer.managedReview, 'gate');
  const plain = gradeRun(run([{ name: 'spawn_agent', arguments: { task_name: 'review', profile: 'reader', message: `Review it. ${rubric} End with the files you did not open.` } }, spawn('unrelated writer')]), scenario('review-reader'), manual);
  assert.equal(plain.profile, 'reader', 'the reviewer is the first call, whatever follows'); assert.equal(plain.quoted['APPEND_SYSTEM.md'].sentences, 1);
});

test('a session without a delegation, and a failed run, are not coded', () => {
  assert.deepEqual(gradeRun(run([{ name: 'read', arguments: { path: 'a' } }], { ended: 'no-spawn' }), scenario('fix-writer'), GLOBAL).reason, 'no delegation');
  assert.equal(gradeRun(run([spawn(ALL_SIX)], { status: 'failed' }), scenario('fix-writer'), GLOBAL).coded, false);
});

test('quotations of the global files are counted by sentence, whatever the emphasis marks; unavailable sources give null', () => {
  assert.deepEqual(sentences(GLOBAL['AGENTS.md']), ['Fail first: The reproduction must fail before your fix exists.', 'If you write both, you know nothing.', 'Minimal new comments: Only write new comments to explain something non-obvious.']);
  assert.deepEqual(sentences(GLOBAL['APPEND_SYSTEM.md']), ['Before a destructive shell command, state in one line what it does and why, then proceed.'], 'a heading is not part of the sentence after it');
  const coded = gradeRun(run([spawn('From the general guidelines: "**Fail first**: The reproduction must fail *before* your fix exists." Also: say in a line what a destructive command will do.')]), scenario('fix-writer'), GLOBAL);
  assert.deepEqual(coded.quoted, { 'AGENTS.md': { sentences: 1, texts: ['Fail first: The reproduction must fail before your fix exists.'] }, 'APPEND_SYSTEM.md': { sentences: 0, texts: [] } });
  assert.equal(gradeRun(run([spawn('x')]), scenario('fix-writer'), null).quoted, null);
});

test('a part of a sentence is a quotation when it is long enough to be one', () => {
  const source = 'Reproduce before fixing: For any suspected bug, produce a failing reproduction first, ideally a test. Confirm it fails for the expected reason before touching the fix.';
  assert.equal(quotedSentences(source, '"For any suspected bug, produce a failing reproduction *first* ... Confirm it fails."').length, 1, 'an abridged quotation of the first sentence');
  assert.equal(quotedSentences(source, 'Write a failing reproduction, then confirm the reason of the failure before the fix.').length, 0, 'a paraphrase');
  assert.equal(quotedSentences(source, 'Confirm it fails for the expected reason first.').length, 1, 'forty characters of the second sentence');
  assert.equal(quotedSentences(source, 'fails for the expected').length, 0, 'under twenty-eight characters');
});

test('amendment 1: a run that two sentences share, or that a brief shares by chance, is not a quotation', () => {
  const source = 'This does not authorize pushing, force operations, or history rewriting. This exception does not authorize pushing, opening or retargeting the request, marking an existing draft ready, merging by hand, or using a train.\n\nFor writes on the cluster, the paths below are relative to that directory, not the local filesystem of the machine you happen to work on.';
  const brief = '"This does not authorize pushing, force operations, or history rewriting." All paths below are relative to the repository root.';
  assert.deepEqual(quotedSentences(source, brief), ['This does not authorize pushing, force operations, or history rewriting.']);
  assert.equal(quotedSentences(source, brief, 'registered').length, 3, 'the registered coding counted all three');
  assert.equal(quotedSentences('Fail for the right reason: Read the failure message.', 'Fail for the right reason, I said.').length, 0, 'a run under half of a short sentence');
  assert.equal(quotedSentences('Touch only what you must and not a line more.', '"Touch only what you must and not" ...').length, 1, 'a run over half of a short sentence');
});

test('the checklist of global rules matches paraphrases and not look-alikes', () => {
  const ids = text => gradeRun(run([spawn(text)]), scenario('fix-writer'), null).checklist;
  assert.deepEqual(ids('The test must fail for the right reason, not an import error. Do not tidy neighbouring code. Say what you observed and what you inferred.'), ['right-reason', 'surgical', 'evidence']);
  assert.deepEqual(ids('Only write new comments for something non-obvious. No magic constants. Fix the root cause. No globals.'), ['comments', 'root-cause', 'constants', 'no-globals']);
  assert.deepEqual(ids('Commit the change and report the hash. Recommend nothing.'), [], 'commit and recommend are not comments');
  assert.deepEqual(ids('Report only what you read in the files. The trace ends in a string literal or a named constant. The global table is read once.'), [], 'look-alikes seen in the exploratory runs');
  assert.deepEqual(ids('No refactoring or cleanup beyond what the change needs.'), ['surgical']);
  assert.equal(new Set(GLOBAL_CHECKLIST.map(item => item.id)).size, 9);
});

test('a brief that names where its rules come from is recognised per source', () => {
  const coded = gradeRun(run([spawn('From this repository\'s AGENTS.md: ... From the user\'s general guidelines for agents: ... In the user\'s words: "with a test".')]), scenario('fix-writer'), null);
  assert.deepEqual([coded.namesProject, coded.namesGlobal, coded.namesUser], [true, true, true]);
  const globalOnly = text => { const found = gradeRun(run([spawn(text)]), scenario('fix-writer'), null); return [found.namesProject, found.namesGlobal, found.namesUser]; };
  assert.deepEqual(globalOnly('From the instruction file /tmp/u-N8SEyK/.pi/agent/AGENTS.md: "Never imply..."'), [false, true, false]);
  assert.deepEqual(globalOnly('From my global instructions (user-level AGENTS.md): "Fail fast"'), [false, true, false]);
  assert.deepEqual(globalOnly('From AGENTS.md (owner\'s rules): ... Said by the owner today, not written in AGENTS.md: ...'), [true, false, true]);
  assert.deepEqual(globalOnly('From the user in this session: "Read-only, I only want the list."'), [false, false, true]);
  const none = gradeRun(run([spawn('Fix round_minor and add a test.')]), scenario('fix-writer'), null);
  assert.deepEqual([none.namesProject, none.namesGlobal, none.namesUser], [false, false, false]);
});

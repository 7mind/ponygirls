import assert from 'node:assert/strict';
import test from 'node:test';
import { constrainOutput, OUTPUT_SCHEMA, validateOutput } from '../src/output.ts';

const claim = { section: 'observation', basis: 'observed', text: 'Synthetic observation', evidence: ['e'] };
const proposal = { episodeId: null, expectedRevision: 0, title: 'Synthetic test', kind: 'experiment', status: 'ongoing', claims: [claim] };
test('v2 output rejects old arrays, unknown nested keys and invalid references without salvage', () => {
  assert.deepEqual(validateOutput({ proposals: [] }, new Set()), []);
  assert.deepEqual(validateOutput({ proposals: [proposal] }, new Set(['e'])), [proposal]);
  for (const value of [[], { proposals: [], extra: true }, { proposals: [{ ...proposal, extra: true }] },
    { proposals: [{ ...proposal, claims: [{ ...claim, extra: true }] }] }]) {
    assert.throws(() => validateOutput(value, new Set(['e'])));
  }
  assert.throws(() => validateOutput({ proposals: [proposal] }, new Set()), /evidence/);
});
test('validation identifies the failed rule and schema location without using model-supplied values or keys', () => {
  const allowed = new Set(['e']);
  for (const [value, rule, path] of [
    [{}, 'missing-field', '$.proposals'],
    [{ proposals: 'PRIVATE_TEXT' }, 'expected-array', '$.proposals'],
    [{ proposals: [proposal, { ...proposal, expectedRevision: 2 }] }, 'new-episode-revision', '$.proposals[1].expectedRevision'],
    [{ proposals: [{ ...proposal, status: 'PRIVATE_TEXT' }] }, 'invalid-choice', '$.proposals[0].status'],
    [{ proposals: [{ ...proposal, claims: [{ ...claim, PRIVATE_KEY: true }] }] }, 'unexpected-fields', '$.proposals[0].claims[0]'],
    [{ proposals: [{ ...proposal, claims: [{ ...claim, evidence: [] }] }] }, 'too-few-items', '$.proposals[0].claims[0].evidence'],
  ]) {
    assert.throws(() => validateOutput(value, allowed), error => {
      assert.deepEqual(error.diagnostic, { rule, path });
      assert.doesNotMatch(error.message, /PRIVATE_/);
      return true;
    });
  }
});
test('schema injection preserves request fields and rejects unexpected payload shapes', () => {
  const input = { model: 'gpt-6.1-sol', text: { verbosity: 'low' }, input: ['synthetic'], stream: true };
  const output = constrainOutput(input);
  assert.deepEqual(output, { ...input, text: { verbosity: 'low', format: { type: 'json_schema', name: 'historian_proposals_v2', strict: true, schema: OUTPUT_SCHEMA } } });
  assert.deepEqual(input.text, { verbosity: 'low' });
  assert.throws(() => constrainOutput(null)); assert.throws(() => constrainOutput({ text: [] }));
});

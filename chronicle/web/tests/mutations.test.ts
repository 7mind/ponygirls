import { test } from 'node:test';
import assert from 'node:assert/strict';
import { MassRetryCounts, MassRetryPlan, MassRetryResult, Operation_ApplyMassRetry, Operation_ApplyOwnerReindex, OwnerReindexResult, Result_MassRetried, Result_MassRetryPreview, Result_OwnerReindexed, Operation_ApplyRetryFailed, Operation_CreateGroup, Operation_MintToken, MutationReceipt, Result_Mutation, Result_RetryFailed, Result_RetryFailedPreview, Result_Token, RetryFailedCounts, RetryFailedPlan, RetryFailedResult, Scope, TokenInfo, TokenResult } from '../src/api.ts';
import { validateMutationResult } from '../src/mutations.ts';
import { RequestFailure } from '../src/transport/types.ts';

const REQUEST_ID = '00000000-0000-4000-8000-000000000001';
const OTHER_REQUEST_ID = '00000000-0000-4000-8000-000000000002';
const TARGET_PROFILE = 'synthetic-target-profile';
function fixture() {
  const counts = new RetryFailedCounts(9007199254740993n, 2n, 3n, 4n, 5n, 6n, 7n);
  const operation = new Operation_ApplyRetryFailed(TARGET_PROFILE, 'synthetic-selection-hash', true);
  const result = new RetryFailedResult(REQUEST_ID, TARGET_PROFILE, counts.eligibleCurrentFailed, counts);
  const generic = new Result_Mutation(new MutationReceipt(REQUEST_ID, 'ApplyRetryFailed', undefined));
  const token = new Result_Token(new TokenResult(new TokenInfo(OTHER_REQUEST_ID, 'Synthetic token', [Scope.Read], '2026-10-26T12:00:00Z', false), undefined));
  return { counts, operation, result, generic, token };
}

test('BA specified: bulk apply accepts only its typed result and preserves exact server counts', () => {
  const { operation, result } = fixture(), reply = new Result_RetryFailed(result);
  const accepted = validateMutationResult(operation, reply, REQUEST_ID);
  assert.equal(accepted, reply);
  assert.ok(accepted instanceof Result_RetryFailed);
  assert.equal(accepted.result.retried, 9007199254740993n);
  assert.equal(accepted.result.counts.unchangedComplete, 7n);
});

function assertUnverifiedReply(check: () => unknown, message: RegExp, requestId: string) {
  assert.throws(check, cause => {
    assert.ok(cause instanceof RequestFailure);
    assert.match(cause.message, message);
    assert.equal(cause.code, 'unverified-result');
    assert.equal(cause.outcome, 'uncertain');
    assert.equal(cause.receiptId, requestId);
    return true;
  });
}

test('BA regression: a delivered bulk reply with the wrong result type retains uncertain original identity', () => {
  const { operation, generic, token, counts } = fixture();
  for (const reply of [generic, token, new Result_RetryFailedPreview(new RetryFailedPlan(TARGET_PROFILE, 'synthetic-selection-hash', counts))]) {
    assertUnverifiedReply(() => validateMutationResult(operation, reply, REQUEST_ID), /Unexpected mutation response/, REQUEST_ID);
  }
});

test('BA regression: a bulk reply with the wrong request identity or profile retains uncertain original identity', () => {
  const { operation, result } = fixture();
  assertUnverifiedReply(() => validateMutationResult(operation, new Result_RetryFailed(result.with({ requestId: OTHER_REQUEST_ID })), REQUEST_ID), /Receipt identity mismatch/, REQUEST_ID);
  assertUnverifiedReply(() => validateMutationResult(operation, new Result_RetryFailed(result.with({ targetProfile: 'changed-target-profile' })), REQUEST_ID), /Receipt target profile mismatch/, REQUEST_ID);
});

test('BA specified: a bulk result cannot confirm another operation or a token mint', () => {
  const { result } = fixture();
  for (const operation of [new Operation_CreateGroup('Synthetic group'), new Operation_MintToken('Synthetic token', [Scope.Read])]) {
    assert.throws(() => validateMutationResult(operation, new Result_RetryFailed(result), REQUEST_ID), cause => {
      assert.ok(cause instanceof Error);
      assert.ok(!(cause instanceof RequestFailure));
      assert.match(cause.message, /Unexpected mutation response/);
      return true;
    });
  }
});

test('BA specified: existing group and token responses retain their accepted result types', () => {
  const { generic, token } = fixture();
  assert.equal(validateMutationResult(new Operation_CreateGroup('Synthetic group'), generic, REQUEST_ID), generic);
  assert.equal(validateMutationResult(new Operation_MintToken('Synthetic token', [Scope.Read]), token, REQUEST_ID), token);
});

test('BA regression: rebuild acceptance queues every captured HEAD with zero skipped, retaining exact i64 counters', () => {
  const operation = new Operation_ApplyOwnerReindex(TARGET_PROFILE, 'selection-hash', true);
  for (const counts of [[0n, 0n, 0n, 0n], [1n, 1n, 0n, 0n], [3n, 3n, 0n, 8n], [9007199254740995n, 9007199254740995n, 0n, 9007199254740996n]] as const) {
    const reply = new Result_OwnerReindexed(new OwnerReindexResult(REQUEST_ID, TARGET_PROFILE, counts[0], counts[1], counts[2], counts[3]));
    assert.equal(validateMutationResult(operation, reply, REQUEST_ID), reply);
    assert.equal(reply.result.invalidatedClaims, counts[3]);
  }
});
test('BA regression: rebuild acceptance rejects partial queueing, skipped HEADs, impossible totals, negatives and non-bigints', () => {
  const operation = new Operation_ApplyOwnerReindex(TARGET_PROFILE, 'selection-hash', true), result = new OwnerReindexResult(REQUEST_ID, TARGET_PROFILE, 1n, 0n, 0n, 0n);
  for (const invalid of [result, result.with({ heads: 3n, queued: 1n }), result.with({ heads: 9007199254740995n, queued: 1n, alreadyCurrent: 9007199254740993n }), result.with({ queued: 1n, alreadyCurrent: 1n }), result.with({ heads: -1n }), result.with({ queued: -1n }), result.with({ alreadyCurrent: -1n }), result.with({ invalidatedClaims: -1n }), result.with({ heads: 1 as unknown as bigint }), result.with({ queued: 0 as unknown as bigint }), result.with({ alreadyCurrent: 0 as unknown as bigint }), result.with({ invalidatedClaims: 0 as unknown as bigint })]) {
    assertUnverifiedReply(() => validateMutationResult(operation, new Result_OwnerReindexed(invalid), REQUEST_ID), /Invalid archive rebuild acceptance counts/, REQUEST_ID);
  }
});
test('BA regression: all-HEAD rebuild populations do not relax receipt request or profile binding', () => {
  const operation = new Operation_ApplyOwnerReindex(TARGET_PROFILE, 'selection-hash', true), result = new OwnerReindexResult(REQUEST_ID, TARGET_PROFILE, 1n, 0n, 0n, 0n);
  assertUnverifiedReply(() => validateMutationResult(operation, new Result_OwnerReindexed(result.with({ requestId: OTHER_REQUEST_ID })), REQUEST_ID), /Receipt identity mismatch/, REQUEST_ID);
  assertUnverifiedReply(() => validateMutationResult(operation, new Result_OwnerReindexed(result.with({ targetProfile: 'other-profile' })), REQUEST_ID), /Receipt target profile mismatch/, REQUEST_ID);
});

// Unit MR (the mass retry), MR.R19: the acknowledgement of `ApplyMassRetry` is `MassRetried` under the request's id and the
// confirmed target profile, as the CLI checks it (cli/src/wire.ts).
function massRetry() {
  const { counts } = fixture();
  const operation = new Operation_ApplyMassRetry(TARGET_PROFILE, 'synthetic-selection-hash', true);
  const renewal = new MassRetryCounts(9007199254740990n, 3n, 9007199254740994n, 1n, counts);
  return { operation, renewal, result: new MassRetryResult(REQUEST_ID, TARGET_PROFILE, renewal) };
}
test('MR.R19: a mass retry apply accepts only its typed result and preserves exact server counts', () => {
  const { operation, result } = massRetry(), reply = new Result_MassRetried(result);
  assert.equal(validateMutationResult(operation, reply, REQUEST_ID), reply);
  assert.equal(reply.result.counts.requeued + reply.result.counts.renewed, reply.result.counts.retry.eligibleCurrentFailed);
  assert.equal(reply.result.counts.renewedWindows, 9007199254740994n);
});
test('MR.R19: a delivered mass retry reply with another result type retains uncertain original identity', () => {
  const { operation, renewal } = massRetry(), { generic, token, result } = fixture();
  for (const reply of [generic, token, new Result_MassRetryPreview(new MassRetryPlan(TARGET_PROFILE, 'synthetic-selection-hash', renewal)), new Result_RetryFailed(result), new Result_OwnerReindexed(new OwnerReindexResult(REQUEST_ID, TARGET_PROFILE, 3n, 3n, 0n, 0n))]) {
    assertUnverifiedReply(() => validateMutationResult(operation, reply, REQUEST_ID), /Unexpected mutation response/, REQUEST_ID);
  }
});
test('MR.R19: a mass retry reply with another request identity or target profile retains uncertain original identity', () => {
  const { operation, result } = massRetry();
  assertUnverifiedReply(() => validateMutationResult(operation, new Result_MassRetried(result.with({ requestId: OTHER_REQUEST_ID })), REQUEST_ID), /Receipt identity mismatch/, REQUEST_ID);
  assertUnverifiedReply(() => validateMutationResult(operation, new Result_MassRetried(result.with({ targetProfile: 'changed-target-profile' })), REQUEST_ID), /Receipt target profile mismatch/, REQUEST_ID);
});
test('MR.R19: a mass retry result confirms no other operation: not the retry of failed jobs, a rebuild, a group or a token mint', () => {
  const { result } = massRetry(), reply = new Result_MassRetried(result);
  for (const [operation, message] of [[new Operation_ApplyRetryFailed(TARGET_PROFILE, 'synthetic-selection-hash', true), /Unexpected mutation response/], [new Operation_ApplyOwnerReindex(TARGET_PROFILE, 'selection-hash', true), /Unexpected archive rebuild response/]] as const) {
    assertUnverifiedReply(() => validateMutationResult(operation, reply, REQUEST_ID), message, REQUEST_ID);
  }
  for (const operation of [new Operation_CreateGroup('Synthetic group'), new Operation_MintToken('Synthetic token', [Scope.Read])]) {
    assert.throws(() => validateMutationResult(operation, reply, REQUEST_ID), cause => {
      assert.ok(cause instanceof Error);
      assert.ok(!(cause instanceof RequestFailure));
      assert.match(cause.message, /Unexpected mutation response/);
      return true;
    });
  }
});

import { test } from 'node:test';
import assert from 'node:assert/strict';
import { ExpressionHint, ExpressionHintKind, ExpressionHintsResult, Operation_ApplyOwnerReindex, OwnerReindexResult, Result_OwnerReindexed, Result_Mutation, MutationReceipt, ContentView, PassageFormat, PassagePoint, PassageInfo, PassageSourceSpan, PassagesResult, PassageSpansResult, McpTestLimits, McpTestSnapshot, McpTestState, McpTestItem_ToolCall, McpTestItem_ToolResult, McpTestItem_Response, McpTestEvent, ModelPurpose, ModelRateBasis, ModelUsageSlice, ModelUsageResult, IndexingSettings, TokenRateWindow } from '../src/api.ts';
import { acceptExpressionHint, preselectedHint, scalarBoundary, scalarUtf8Bytes } from '../src/completion.ts';
import { validateMutationResult } from '../src/mutations.ts';
import { RequestFailure } from '../src/transport/types.ts';
import { validatePassages, validatePassageSpans } from '../src/passages.ts';
import { appendMcpPage, traceItems } from '../src/mcp-trace.ts';
import { encodeUeba, Failure, Result_McpTestRun, ServerEnvelope } from '../src/api.ts';
import { validateModelUsage } from '../src/model-usage.ts';
const ID = '00000000-0000-4000-8000-000000000001', OTHER = '00000000-0000-4000-8000-000000000002', NOW = '2026-10-26T12:00:00Z';
const limits = new McpTestLimits(4, 8, 16384, 65536, 131072, 524288, 1048576, 256, 49152, 900, 600);
function hints(start: number, end: number, text: string, caret: number) { const hint = new ExpressionHint(ExpressionHintKind.Value, text, text, caret); return { hint, result: new ExpressionHintsResult('server-query-hash', NOW, start, end, [hint], false) }; }
test('BA specified: completions replace the whole server range without changing Unicode, escapes or text outside it', () => {
  const expression = '猫🦄 AND project:"old\\:value" OR tag:"retained"', start = expression.indexOf('"old'), end = expression.indexOf(' OR');
  const { hint, result } = hints(start, end, '"new\\\\path\\\"quoted\\:x"', 5);
  const accepted = acceptExpressionHint(expression, result, hint);
  assert.equal(accepted.expression, expression.slice(0, start) + hint.insertText + expression.slice(end)); assert.equal(accepted.caret, start + 5);
  assert.equal(scalarBoundary('🦄', 1), false); assert.equal(scalarBoundary('🦄', 2), true);
});
test('BA specified: invalid surrogate boundaries and unpaired insertion scalars fail closed', () => {
  for (const [start, end, text, caret] of [[1, 2, 'x', 1], [0, 2, '🦄', 1], [0, 2, '\ud800', 1]] as const) { const { hint, result } = hints(start, end, text, caret); assert.throws(() => acceptExpressionHint('🦄 end', result, hint), /Unicode|surrogate/); }
  assert.equal(scalarUtf8Bytes('猫🦄'), 7); assert.throws(() => scalarUtf8Bytes('\udc00'), /surrogate/);
  assert.equal(scalarUtf8Bytes('🦄'.repeat(4096)), limits.maximumPromptBytes); assert.equal(scalarUtf8Bytes('🦄'.repeat(4097)), 16388);
});
test('BA specified: a hint is preselected only when it continues the term as it is typed up to the caret', () => {
  const field = (name: string) => new ExpressionHint(ExpressionHintKind.Field, name, `${name}:`, name.length + 1), operator = (name: string) => new ExpressionHint(ExpressionHintKind.Operator, name, name, name.length);
  const value = (name: string, separator: string) => new ExpressionHint(ExpressionHintKind.Value, name, JSON.stringify(name) + separator, name.length + 2 + separator.length);
  /** The hint preselected for `expression` with the caret at `caret`, when the server answers the range `start`..`end` and `served`. */
  const preselected = (expression: string, caret: number, start: number, end: number, served: ExpressionHint[]) => preselectedHint(expression, caret, new ExpressionHintsResult('server-query-hash', NOW, start, end, served, false));
  const statuses = [value('complete', ''), value('failed', '')], arches = [value('arch', ''), value('architecture', '')];
  // Nothing of a term is typed: after a space, in an empty expression, and after whitespace that follows a field's colon.
  assert.equal(preselected('test ', 5, 5, 5, [operator('AND'), operator('NOT'), field('after')]), null);
  assert.equal(preselected('', 0, 0, 0, [operator('NOT'), field('after')]), null);
  assert.equal(preselected('status: ', 8, 8, 8, statuses), null);
  // Bare words (field or operator prefixes) are NEVER auto-preselected so Enter submits natural-language searches predictably.
  assert.equal(preselected('pro', 3, 0, 3, [field('producer'), field('project')]), null);
  assert.equal(preselected('x an', 4, 2, 4, [operator('AND')]), null);
  assert.equal(preselected('x AN', 4, 2, 4, [operator('AND')]), null);
  assert.equal(preselected('tag', 3, 0, 3, [field('tag'), field('tags')]), null);
  // A value: directly after the colon, and from its beginning, bare or in an open quote.
  assert.equal(preselected('status:', 7, 7, 7, statuses), 0);
  assert.equal(preselected('status:f', 8, 7, 8, [value('failed', '')]), 0);
  assert.equal(preselected('tag:"arch', 9, 4, 9, arches), 0);
  // The term already is what a hint inserts: an operator or a value in either case, a value bare, quoted or escaped.
  assert.equal(preselected('x and', 5, 2, 5, [operator('AND')]), null);
  assert.equal(preselected('status:failed', 13, 7, 13, [value('failed', '')]), null);
  assert.equal(preselected('status:FAILED', 13, 7, 13, [value('failed', '')]), null);
  assert.equal(preselected('status:"failed"', 15, 7, 15, [value('failed', '')]), null);
  assert.equal(preselected('tag:arch', 8, 4, 8, arches), null, 'a longer value beside it does not replace the typed one');
  assert.equal(preselected('tag:"\\u0061rch"', 15, 4, 15, arches), null, 'a JSON escape spells the same value');
  assert.equal(preselected('tag:a\\:b', 8, 4, 8, [value('a:b', ''), value('a:bc', '')]), null, 'a backslash escape spells the same value');
  assert.equal(preselected('tag:"architec"', 14, 4, 14, [value('architecture', '')]), null, 'a quoted literal that is closed is not continued');
  // The term goes on after the caret: a hint replaces the whole range, so none is inserted unasked.
  assert.equal(preselected('project:', 3, 0, 8, [field('producer'), field('project')]), null, 'the caret in a field name that has its colon');
  assert.equal(preselected('status :failed', 3, 0, 8, [field('status')]), null);
  assert.equal(preselected('status:  failed', 8, 8, 15, statuses), null, 'the caret before a value');
  assert.equal(preselected('status:failedOR', 13, 7, 15, [value('failed', ' ')]), null);
  assert.equal(preselected('project:old', 9, 8, 11, [value('older', '')]), null, 'the caret in a value');
  // A hint that does not continue the typed word is not preselected.
  assert.equal(preselected('zoom', 4, 0, 4, [field('project')]), null);
});
test('BA specified: owner reprocess result must match original action ID, target and exact nonnegative i64 shape', () => {
  const operation = new Operation_ApplyOwnerReindex('target', 'hash', true), result = new OwnerReindexResult(ID, 'target', 9007199254740995n, 9007199254740995n, 0n, 8n), valid = new Result_OwnerReindexed(result);
  assert.equal(validateMutationResult(operation, valid, ID), valid);
  for (const invalid of [new Result_Mutation(new MutationReceipt(ID, 'ApplyOwnerReindex', undefined)), new Result_OwnerReindexed(result.with({ requestId: OTHER })), new Result_OwnerReindexed(result.with({ targetProfile: 'other' })), new Result_OwnerReindexed(result.with({ queued: -1n })), new Result_OwnerReindexed(result.with({ queued: 0n })), new Result_OwnerReindexed(result.with({ alreadyCurrent: 1n })),  new Result_OwnerReindexed(result.with({ heads: 0n }))]) {
    assert.throws(() => validateMutationResult(operation, invalid, ID), cause => cause instanceof RequestFailure && cause.outcome === 'uncertain' && cause.receiptId === ID);
  }
});
const view = new ContentView(1, ID);
function passage() { return new PassageInfo(OTHER, 0, 'A', ['synthetic'], new PassagePoint('m1', 0, 29), new PassagePoint('m2', 1, 7), 50n, 2n, 4n); }
test('BA specified: passage pages retain exact pins and reject unverified formats, inverted extents and oversized pages', () => {
  const page = new PassagesResult(view, PassageFormat.ContextAwareProblems, [passage()], 1n, 0);
  assert.equal(validatePassages(page, view, 0), page);
  for (const invalid of [page.with({ view: new ContentView(2, ID) }), page.with({ offset: 40 }), page.with({ passages: Array.from({ length: 41 }, passage), total: 41n }), page.with({ format: 'Unknown' as PassageFormat }), page.with({ passages: [passage().with({ end: new PassagePoint('m1', 0, 0) })] })]) assert.throws(() => validatePassages(invalid, view, 0));
  for (const format of [PassageFormat.ContextAwareProblems, PassageFormat.Unindexed]) assert.equal(validatePassages(new PassagesResult(view, format, [], 0n, 0), view, 0).passages.length, 0);
  for (const format of [PassageFormat.LegacyAnnotations, PassageFormat.ContiguousProblems]) assert.throws(() => validatePassages(new PassagesResult(view, format, [], 0n, 0), view, 0), /Unverified passage metadata format/);
});
test('BA specified: bounded span pages cannot cross passage/view identity or fabricate empty ranges', () => {
  const page = new PassageSpansResult(view, OTHER, [new PassageSourceSpan('m1', 0, 29, 36)], 85n, 0);
  assert.equal(validatePassageSpans(page, view, OTHER, 0), page);
  for (const invalid of [page.with({ passageId: ID }), page.with({ spans: [new PassageSourceSpan('m1', 0, 36, 29)] }), page.with({ view: new ContentView(1, OTHER) })]) assert.throws(() => validatePassageSpans(invalid, view, OTHER, 0));
});
function event(sequence: number, item: McpTestEvent['item']) { return new McpTestEvent(BigInt(sequence), NOW, item); }
function snapshot(events: McpTestEvent[], hasMore: boolean, state: McpTestState) { return new McpTestSnapshot(ID, OTHER, state, NOW, events, 4n, hasMore, undefined); }
test('BA specified: multipart MCP items reconstruct full scalar text across pages, never page metadata as cursor', () => {
  const first = [event(1, new McpTestItem_ToolCall('call', 'actual_dynamic_tool', 0, 1, '{"q":"猫"}')), event(2, new McpTestItem_ToolResult('call', 0, 2, '{"source":"🦄'))];
  const partial = appendMcpPage([], snapshot(first, true, McpTestState.Complete), ID, OTHER, limits);
  assert.equal(partial.at(-1)!.sequence, 2n); assert.equal(traceItems(partial)[1]!.text, null);
  const full = appendMcpPage(partial, snapshot([event(3, new McpTestItem_ToolResult('call', 1, 2, '猫"}')), event(4, new McpTestItem_Response(0, 1, '<script>literal</script>'))], false, McpTestState.Complete), ID, OTHER, limits);
  assert.equal(traceItems(full)[1]!.text, '{"source":"🦄猫"}'); assert.equal(traceItems(full)[2]!.text, '<script>literal</script>');
});
test('BA specified: MCP run mismatches, sequence gaps, duplicate parts, incomplete terminals and overflow fail explicitly', () => {
  const response = event(1, new McpTestItem_Response(0, 2, 'first'));
  assert.throws(() => appendMcpPage([], snapshot([response], false, McpTestState.Complete), ID, OTHER, limits), /incomplete/);
  assert.throws(() => appendMcpPage([], snapshot([response.with({ sequence: 2n })], true, McpTestState.Running), ID, OTHER, limits), /sequence/);
  assert.throws(() => appendMcpPage([], snapshot([response], true, McpTestState.Running), OTHER, OTHER, limits), /identity/);
  assert.throws(() => appendMcpPage([], snapshot([response], true, McpTestState.Running), ID, OTHER, limits.with({ maximumTraceBytes: 1 })), /limit/);
  assert.throws(() => traceItems([response, response.with({ sequence: 2n })]), /Conflicting/);
});
function usage() {
  const rate = new TokenRateWindow(9007199254740993n, 2n, 1n, undefined, 9007199254740994n), zero = new TokenRateWindow(0n, 0n, 0n, 0, undefined);
  return new ModelUsageResult(NOW, NOW, NOW, NOW, 9990, ModelRateBasis.ProviderReportedCompletedCalls, new IndexingSettings(2, 3, 8), Object.values(ModelPurpose).map(purpose => new ModelUsageSlice(purpose, 1, 4n, 1n, 0n, 1n, rate, purpose.includes('Embedding') ? undefined : zero, purpose.includes('Embedding') ? undefined : zero)));
}
test('BA specified: completed-call usage retains bigints, unknown versus zero versus N/A and exactly four purposes', () => {
  const result = usage(); assert.equal(validateModelUsage(result), result);
  assert.equal(result.samples[0]!.input.knownTokens, 9007199254740993n); assert.equal(result.samples[0]!.input.tokensPerSecond, undefined);
  assert.equal(result.samples[0]!.output!.tokensPerSecond, 0); assert.equal(result.samples.find(sample => sample.purpose === ModelPurpose.QueryEmbedding)!.output, undefined);
  for (const invalid of [result.with({ samples: result.samples.slice(1) }), result.with({ coveredMillis: 10001 }), result.with({ samples: [...result.samples.slice(0, 3), result.samples[0]!] }), result.with({ samples: result.samples.map(sample => sample.with({ input: sample.input.with({ tokensPerSecond: 0 }) })) })]) assert.throws(() => validateModelUsage(invalid));
});

test('BA regression: MCP exact encoded page budgets and malformed scalar parts fail closed', () => {
  const item = event(1, new McpTestItem_Response(0, 1, 'literal 猫🦄\n'));
  const page = snapshot([item], false, McpTestState.Complete).with({ lastSequence: 1n });
  const bytes = encodeUeba(ServerEnvelope.binCodec(), new ServerEnvelope(ID, new Result_McpTestRun(page))).byteLength;
  assert.deepEqual(appendMcpPage([], page, ID, OTHER, limits.with({ pageBytes: bytes })), [item]);
  for (const pageBytes of [1, bytes - 1]) assert.throws(() => appendMcpPage([], page, ID, OTHER, limits.with({ pageBytes })), /page.*limit/i);
});
test('BG regression: a paged MCP trace costs its one-event capture frames, not escaped JSON or later page metadata', () => {
  const text = JSON.stringify({ result: '"\\猫'.repeat(1000) });
  const call = event(1, new McpTestItem_ToolCall('call', 'read', 0, 1, '{}'));
  const capturedAt = '2026-10-26T12:00:01.123456789Z';
  const result = [text.slice(0, 2000), text.slice(2000)].map((part, index) =>
    new McpTestEvent(BigInt(index + 2), capturedAt, new McpTestItem_ToolResult('call', index, 2, part)));
  // Capture frames have no failure and carry the time of the capture, not of a later read.
  const captureBytes = [call, ...result].map(item => {
    const captured = new McpTestSnapshot(ID, OTHER, McpTestState.Running, item.observedAt, [item], item.sequence - 1n, false, undefined);
    return encodeUeba(ServerEnvelope.binCodec(), new ServerEnvelope(ID, new Result_McpTestRun(captured))).byteLength;
  });
  const maximumTraceBytes = captureBytes.reduce((a, b) => a + b, 0), exact = limits.with({ maximumTraceBytes });
  const previous = appendMcpPage([], snapshot([call], true, McpTestState.Running).with({ lastSequence: 3n }), ID, OTHER, exact);
  const terminal = snapshot(result, false, McpTestState.Failed).with({ observedAt: '2026-10-26T12:00:02Z', lastSequence: 3n, failure: new Failure('failed', 'after capture') });
  const full = appendMcpPage(previous, terminal, ID, OTHER, exact);
  assert.equal(traceItems(full)[1]!.text, text);
  assert.throws(() => appendMcpPage(previous, terminal, ID, OTHER, exact.with({ maximumTraceBytes: maximumTraceBytes - 1 })), /trace.*limit/i);
  assert.throws(() => appendMcpPage(previous, terminal, ID, OTHER, exact.with({ maximumEvents: full.length - 1 })), /trace.*limit/i);
  // A later poll with no new events does not consume any trace budget.
  assert.deepEqual(appendMcpPage(full, terminal.with({ events: [] }), ID, OTHER, exact), full);
});
test('BA regression: MCP part text cannot hide unpaired scalars behind JSON escaping', () => {
  assert.throws(() => appendMcpPage([], snapshot([event(1, new McpTestItem_Response(0, 1, '\ud800'))], false, McpTestState.Complete), ID, OTHER, limits), /surrogate/);
});
test('BA specified: missing generation output is unknown/error, never mislabeled embedding N/A', () => {
  const result = usage();
  assert.throws(() => validateModelUsage(result.with({ samples: result.samples.map(sample => sample.purpose === ModelPurpose.Annotation ? sample.with({ output: undefined }) : sample) })), /applicability/);
  assert.throws(() => validateModelUsage(result.with({ samples: result.samples.map(sample => sample.purpose === ModelPurpose.DocumentEmbedding ? sample.with({ output: new TokenRateWindow(0n, 0n, 0n, 0, undefined) }) : sample) })), /applicability/);
});

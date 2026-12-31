// Node tests of the DOM-free part of the Models view (shared/models-web/models-client.js): a fake fetch, no network; the
// refresh runs on a controlled clock and controlled timers.
// Run: node --test shared/models-web/tests/models-client.test.mjs
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';
import { MAX_MODELS_BYTES, UEBA_MEDIA_TYPE, encodeModelsResponse, decodeModelsResponse } from '../models-ueba.js';
import {
  CHART_MIN_WIDTH, FAILURE_KINDS, HISTORY_REFRESH_MS, MODELS_REQUEST_TIMEOUT_MS, ModelsApiError, ModelsResponseError, ModelsVersionError, RANGES, RANGE_SHAPES,
  SUMMARY_REFRESH_MS, barWidth, classifyFailure, createModelsClient, createRefresher, describeHistory, describeSummary, entryOf, formatAge, formatCount, formatDay, formatMillis,
  formatRate, formatShare, formatSpan, formatUtc, isAbort, layoutChart, niceScale, timeLabels
} from '../models-client.js';

// The mockups' pages as answers (dev/mock, written by dev/mock/export.mjs): the data of every case that needs a whole answer.
const page = name => JSON.parse(readFileSync(new URL(`../dev/mock/${name}.json`, import.meta.url), 'utf8'));
const CHRONICLE = page('chronicle-models'), CHANGE = page('chronicle-models-change'), HAYSTACK = page('haystack-models'), HELD = page('haystack-models-held'), MANURE = page('manure-models'), BLABBER = page('blabber-models-empty');
const ANNOTATION = page('chronicle-models-annotation');
const clone = value => JSON.parse(JSON.stringify(value));
const edited = (value, edit) => { const copy = clone(value); edit(copy); return copy; };
const at = iso => Date.parse(iso);

const ROOT = '/api/models/v1';
const binary = (status, bytes) => new Response(bytes, { status, headers: { 'Content-Type': UEBA_MEDIA_TYPE } });
const reply = (status, body) => binary(status, encodeModelsResponse(body.range ? `${ROOT}/history/${body.range}` : ROOT, status, body));
// A fake fetch answering from a queue; every request is recorded.
function fakeFetch(...responses) {
  const calls = [];
  const fetch = async (url, options) => {
    calls.push({ url, options });
    const next = responses.shift();
    if (next === undefined) throw new Error(`unexpected request ${url}`);
    if (next instanceof Error) throw next;
    return next;
  };
  return { fetch, calls };
}
const client = fetch => createModelsClient({ fetch, requestTimeoutMs: MODELS_REQUEST_TIMEOUT_MS });
const never = () => new AbortController().signal;
const texts = pieces => pieces.map(piece => (typeof piece === 'string' ? piece : piece.t === 'muted' ? texts(piece.pieces) : piece.t === 'age' ? `<${piece.key}>` : piece.t === 'revision' ? `${piece.strong}${piece.rest}` : piece.text)).join('');
const fact = (card, label) => { const found = card.facts.flat().find(item => item.label === label); return found === undefined ? null : texts(found.pieces); };

// ---------------------------------------------------------------------------------------------
// Reading

test('each resource is one GET of its path, as the dashboard\'s session and accepting only UEBA', async () => {
  const { fetch, calls } = fakeFetch(reply(200, CHRONICLE.summary), reply(200, MANURE.history['7d']));
  const reads = client(fetch);
  assert.deepEqual(await reads.summary(never()), CHRONICLE.summary);
  assert.deepEqual(await reads.history('7d', never()), MANURE.history['7d']);
  assert.deepEqual(calls.map(call => call.url), ['/api/models/v1', '/api/models/v1/history/7d']);
  for (const { options } of calls) {
    assert.deepEqual({ method: options.method, credentials: options.credentials, cache: options.cache, redirect: options.redirect, headers: options.headers }, { method: 'GET', credentials: 'same-origin', cache: 'no-store', redirect: 'error', headers: { Accept: UEBA_MEDIA_TYPE } });
    assert.equal(options.body, undefined);
    assert.ok(options.signal instanceof AbortSignal);
  }
});
test('a range that is none of the four is refused before any request', () => {
  const { fetch, calls } = fakeFetch();
  assert.throws(() => client(fetch).history('2h', never()), /No such range/);
  assert.equal(calls.length, 0);
  assert.deepEqual(RANGES, ['1h', '24h', '7d', '30d']);
});
test('a status that is no answer is an error of its own, and the view is told what kind', async () => {
  for (const [status, kind] of [[401, 'unauthorized'], [403, 'unauthorized'], [503, 'unavailable'], [500, 'failed'], [404, 'failed']]) {
    const { fetch } = fakeFetch(reply(status, { code: 'refused', message: `error ${status}` }));
    const cause = await client(fetch).summary(never()).then(() => null, failure => failure);
    assert.ok(cause instanceof ModelsApiError, `status ${status}`);
    assert.equal(cause.status, status);
    assert.equal(classifyFailure(cause), kind);
  }
});
test('a proxy or old server cannot supply a summary, end the session or mark the store unavailable', async () => {
  const bytes = encodeModelsResponse(ROOT, 200, CHRONICLE.summary);
  const legacy = (status, body) => new Response(JSON.stringify(body), { status, headers: { 'Content-Type': 'application/json' } });
  for (const response of [legacy(200, CHRONICLE.summary), legacy(401, { code: 'refused' }), legacy(503, {}),
    binary(200, JSON.stringify(CHRONICLE.summary)), binary(403, 'not a refusal'), binary(200, bytes.slice(0, -1)),
    binary(200, new Uint8Array([...bytes, 0])), new Response(bytes), new Response(bytes, { headers: { 'Content-Type': `${UEBA_MEDIA_TYPE}; charset=utf-8` } })]) {
    const cause = await client(fakeFetch(response).fetch).summary(never()).then(() => null, failure => failure);
    assert.ok(cause instanceof ModelsResponseError); assert.equal(cause.reason, 'no UEBA'); assert.equal(classifyFailure(cause), 'failed');
  }
});
test('oversize replies are cancelled before decoding, whether or not a length is advertised', async () => {
  for (const length of [undefined, MAX_MODELS_BYTES + 1]) {
    let cancelled = false;
    const stream = new ReadableStream({ start(controller) {
      controller.enqueue(encodeModelsResponse(ROOT, 200, CHRONICLE.summary));
      controller.enqueue(new Uint8Array(MAX_MODELS_BYTES));
    }, cancel() { cancelled = true; } });
    const response = binary(200, stream);
    if (length !== undefined) response.headers.set('Content-Length', String(length));
    await assert.rejects(client(fakeFetch(response).fetch).summary(never()), error => error instanceof ModelsResponseError && error.reason === 'too large');
    assert.ok(cancelled);
  }
});
test('the wire keeps all four services’ refusals distinct and includes nullable service fields', () => {
  const body = { code: 'not-found', message: 'not found' };
  for (const value of [body, { ...body, reason: null }, { ...body, reason: 'session' }, { ...body, spans: [], currentRevision: null },
    { ...body, spans: [{ message: '要求', start: 5, end: 9 }], currentRevision: 17 },
    { requestId: '00000000-0000-0000-0000-000000000000', result: { Error: { failure: { code: 'NotFound', message: 'not-found', retryAfterSeconds: null } } } },
    { requestId: '12345678-4321-8765-abcd-ef1212345678', result: { Error: { failure: { code: 'Unavailable', message: 'unavailable', retryAfterSeconds: 7 } } } }]) {
    const path = `${ROOT}/unknown`, bytes = encodeModelsResponse(path, 404, value);
    assert.deepEqual(decodeModelsResponse(path, 404, bytes), value);
    assert.throws(() => decodeModelsResponse(ROOT, 200, bytes));
    assert.throws(() => decodeModelsResponse('/api/account/v1', 404, bytes));
    assert.throws(() => decodeModelsResponse(path, 404, bytes.slice(0, -1)));
  }
});
test('every example published by the plane is readable, including absent members and empty series', async () => {
  const examples = JSON.parse(readFileSync(new URL('../../model-http/src/test/resources/models-answer-examples.json', import.meta.url), 'utf8'));
  assert.ok(Object.keys(examples).length > 0);
  for (const [name, value] of Object.entries(examples)) {
    const reads = client(fakeFetch(reply(200, value)).fetch);
    assert.deepEqual(await (value.range ? reads.history(value.range, never()) : reads.summary(never())), value, name);
  }
  const summary = edited(CHRONICLE.summary, value => { value.annotation.profileIdentity = '000012'; value.embedding.manifest.revision = '001905'; });
  assert.deepEqual(await client(fakeFetch(reply(200, summary)).fetch).summary(never()), summary);
  const bytes = encodeModelsResponse(ROOT, 200, summary);
  for (const path of [`${ROOT}/`, `${ROOT}/history/2h`, `${ROOT}/history/1h/`, `${ROOT}?key=value`]) {
    assert.throws(() => decodeModelsResponse(path, 200, bytes));
    assert.throws(() => encodeModelsResponse(path, 200, summary));
  }
});
test('a missing member, a malformed member and a failure name outside the eleven are refused, none is rendered', async () => {
  const refused = async (body, read) => { const { fetch } = fakeFetch(reply(200, body)); return read(client(fetch)).then(() => null, failure => failure); };
  // Required fields cannot be omitted from UEBA. Empty values can still reach the view's domain checks.
  assert.throws(() => reply(200, edited(CHRONICLE.summary, value => { delete value.at; })));
  assert.throws(() => reply(200, edited(CHRONICLE.summary, value => { delete value.embedding.manifest.model; })));
  const noAt = await refused(edited(CHRONICLE.summary, value => { value.at = ''; }), reads => reads.summary(never()));
  assert.ok(noAt instanceof ModelsResponseError); assert.equal(noAt.reason, 'at');
  const noModel = await refused(edited(CHRONICLE.summary, value => { value.embedding.manifest.model = ''; }), reads => reads.summary(never()));
  assert.equal(noModel.reason, 'embedding.manifest.model');
  const declaredButVerified = await refused(edited(MANURE.summary, value => { value.embedding.identity = { state: 'verified', at: value.at }; }), reads => reads.summary(never()));
  assert.equal(declaredButVerified.reason, 'embedding.identity.state for this source');
  const strange = await refused(edited(CHRONICLE.history['24h'], value => { value.calls[0].failed['model-surprise'] = value.calls[0].completed; }), reads => reads.history('24h', never()));
  assert.ok(strange instanceof ModelsResponseError); assert.equal(strange.reason, 'calls[0].failed.model-surprise');
  const short = await refused(edited(CHRONICLE.history['24h'], value => { value.index.pendingMax.pop(); }), reads => reads.history('24h', never()));
  assert.equal(short.reason, 'index.pendingMax');
  const otherRange = await refused(CHRONICLE.history['24h'], reads => reads.history('7d', never()));
  assert.equal(otherRange.reason, 'range');
  assert.deepEqual(FAILURE_KINDS.flatMap(kind => kind.names).sort(), ['config', 'invalid', 'model-busy', 'model-http', 'model-identity', 'model-json', 'model-output', 'model-response-bound', 'model-timeout', 'model-transport', 'other']);
});
// A history with another number of points: every series of the answer cut or lengthened to it.
function resized(history, points) {
  const before = history.covered.length;
  const walk = value => {
    if (Array.isArray(value)) return value.length === before && value.every(item => item === null || typeof item === 'number') ? Array.from({ length: points }, (_, index) => value[Math.min(index, before - 1)]) : value.map(walk);
    return value !== null && typeof value === 'object' ? Object.fromEntries(Object.entries(value).map(([key, item]) => [key, walk(item)])) : value;
  };
  return walk(history);
}
test('a history is of its range exactly: the range\'s step, its number of points and their span; anything else is refused before it is shaped', async () => {
  assert.deepEqual(Object.fromEntries(Object.entries(RANGE_SHAPES).map(([range, shape]) => [range, [shape.stepSeconds, shape.points]])), { '1h': [60, 60], '24h': [300, 288], '7d': [3600, 168], '30d': [14400, 180] });
  const hour = HAYSTACK.history['1h'], from = Date.parse(hour.from);
  const instant = ms => new Date(ms).toISOString().replace('.000Z', 'Z');
  const refused = async body => { const { fetch } = fakeFetch(reply(200, body)); return client(fetch).history('1h', never()).then(() => null, failure => failure); };
  const reasonOf = async body => { const cause = await refused(body); assert.ok(cause instanceof ModelsResponseError, `refused as a shape: ${cause}`); assert.equal(classifyFailure(cause), 'failed'); return cause.reason; };
  // Sixty points of a second: the span is the product of step and points, and the step is not an hour's.
  assert.equal(await reasonOf({ ...hour, stepSeconds: 1, until: instant(from + 60_000) }), 'stepSeconds');
  // One point over three centuries, in a step of whole minutes.
  const centuries = Date.parse('2326-12-05T13:00:00Z') - from;
  assert.throws(() => reply(200, { ...resized(hour, 1), stepSeconds: centuries / 1000, until: instant(from + centuries) }));
  const longest = 2 ** 31 - 1;
  assert.equal(await reasonOf({ ...resized(hour, 1), stepSeconds: longest, until: instant(from + longest * 1000) }), 'stepSeconds');
  // The hour's step with one point too many, and its span.
  assert.equal(await reasonOf({ ...resized(hour, 61), until: instant(from + 61 * 60_000) }), 'covered');
  assert.equal(await reasonOf({ ...resized(hour, 59), until: instant(from + 59 * 60_000) }), 'covered');
  // The hour's step and points over another span.
  assert.equal(await reasonOf({ ...hour, until: instant(from + 61 * 60_000) }), 'from, until');
  // Each range as the plane answers it is read.
  for (const [range, answer] of [['1h', hour], ['24h', CHRONICLE.history['24h']], ['7d', MANURE.history['7d']]]) {
    const { fetch } = fakeFetch(reply(200, answer));
    assert.deepEqual([(await client(fetch).history(range, never())).covered.length, answer.stepSeconds], [RANGE_SHAPES[range].points, RANGE_SHAPES[range].stepSeconds]);
  }
});
test('an answer of another version is told apart from a broken one, whatever else it holds', async () => {
  for (const body of [{ version: 2, at: '', embedding: null, index: null }, { ...CHRONICLE.summary, version: 2 }]) {
    const { fetch } = fakeFetch(reply(200, body));
    const cause = await client(fetch).summary(never()).then(() => null, failure => failure);
    assert.ok(cause instanceof ModelsVersionError);
    assert.equal(cause.version, 2);
    assert.equal(classifyFailure(cause), 'version');
  }
});
test('a read that gets no answer ends after its time and not before; leaving ends it at once and is no failure', async () => {
  assert.equal(MODELS_REQUEST_TIMEOUT_MS, 15_000);
  // A short time through the client's own parameter: the path is the production one.
  const TIME_MS = 60;
  const hanging = (url, options) => new Promise((resolve, reject) => { options.signal.addEventListener('abort', () => reject(options.signal.reason)); });
  const reads = createModelsClient({ fetch: hanging, requestTimeoutMs: TIME_MS });
  const started = performance.now();
  const cause = await reads.summary(never()).then(() => null, failure => failure);
  assert.ok(performance.now() - started >= TIME_MS - 1, 'not before its time');
  assert.equal(cause.name, 'TimeoutError');
  assert.equal(classifyFailure(cause), 'failed');
  const leaving = new AbortController();
  const left = reads.summary(leaving.signal).then(() => null, failure => failure);
  leaving.abort();
  assert.ok(isAbort(await left, leaving.signal));
  assert.equal(isAbort(cause, never()), false);
});

// ---------------------------------------------------------------------------------------------
// The states of the summary

test('no embedding service: one card says so; no index, no performance', () => {
  const described = describeSummary(BLABBER.summary, null, 'blabber');
  assert.equal(described.cards.length, 1);
  const [card] = described.cards;
  assert.deepEqual([card.state, card.chip.text, card.chip.variant, card.title, card.id, card.facts.length], ['not-configured', 'Not configured', 'neutral', 'Not configured: word search only', null, 0]);
  assert.match(card.none, /^This server has no embedding service in its configuration\. Search finds messages by their words;/);
  assert.deepEqual([described.index, described.earlier, described.roles, described.notices], [null, null, [], []]);
  assert.match(describeSummary(BLABBER.summary, null, 'haystack').cards[0].none, /Search finds records by their words/);
});
test('a declared identity: the last part of the model\'s id, no native width, no runtime, the outline chip', () => {
  const described = describeSummary(MANURE.summary, null, 'manure'), [card] = described.cards;
  assert.deepEqual([card.state, card.chip.text, card.title, card.id], ['in-use', 'In use', 'embeddinggemma-2', 'google/embeddinggemma-2']);
  assert.equal(fact(card, 'Vector'), '768 dimensions · cosine');
  assert.equal(fact(card, 'Runtime'), 'Not stated: a declared identity has no runtime details');
  assert.equal(fact(card, 'Identity'), 'Declared in configuration');
  assert.equal(card.facts[1][0].pieces[0].variant, 'outline');
  assert.equal(fact(card, 'In use since'), '2026-12-02 10:00 UTC· <since> ago');
  assert.equal(described.ages.since, '3 d');
  assert.equal(fact(card, 'Manifest'), '0d3646de…04c8');
  assert.deepEqual(card.facts[1][2].copy, { what: 'manifest id', value: MANURE.summary.embedding.manifest.id });
  assert.deepEqual(described.earlier.rows.map(row => [row.since, row.until, row.name, row.dimensions, row.embedded]), [['2026-10-21 09:30', '2026-12-02 10:00', 'embeddinggemma-2', '768', '18,102']]);
  assert.equal(described.sub.length, 1);
});
test('reported and verified: the manifest\'s name, the cut width, the prompts as texts, the runtime, when it was checked', () => {
  const described = describeSummary(CHRONICLE.summary, null, 'chronicle'), [card, annotation] = described.cards;
  assert.deepEqual([card.state, card.title], ['in-use', 'EmbeddingGemma 2']);
  assert.equal(fact(card, 'Checkpoint'), '914f7f89…:vllm-0.33.0:bf16:text-only:8192:mean');
  assert.equal(card.facts[0][0].copy.value, CHRONICLE.summary.embedding.manifest.revision);
  assert.equal(fact(card, 'Vector'), '256 of 768 dimensions · cosine');
  assert.deepEqual(card.facts[0][2].pieces, [{ t: 'prompts', query: 'task: search result | query: ', document: 'title: none | text: ' }]);
  assert.equal(fact(card, 'Runtime'), 'vLLM 0.33.0 · bfloat16 · mean pooling · up to 8,192 tokens');
  assert.equal(fact(card, 'Identity'), 'Reported by the servicechecked <identity> ago');
  assert.deepEqual([described.ages.identity, described.ages.since], ['12 s', '17 d']);
  assert.deepEqual([annotation.role, annotation.title, annotation.id, fact(annotation, 'Revision'), fact(annotation, 'Request policy'), fact(annotation, 'Identity')],
    ['annotation', 'DeepSeek-V4.1-Flash-1017', 'deepseek-ai/DeepSeek-V4.1-Flash-1017', '2026-10-17', 'strict-json-schema:responseTokens32768', 'Declared in configuration']);
  assert.equal(fact(annotation, 'In use since'), null, 'version 1 has no such time for the annotation model');
  assert.deepEqual(described.roles, ['embedding', 'annotation']);
  assert.deepEqual(described.sub, ['The models this service calls, what its index holds of the embedding model and how the calls went.', 'The figures cover the whole service, not only your conversations.']);
  assert.deepEqual(described.index.figures.map(figure => [figure.status, figure.count, figure.text]),
    [['ok', '5,812,440', ' pieces embedded with this model'], ['idle', '0', ' waiting'], ['warn', '3', ' found by words only'], ['total', null, 'of 5,812,443 pieces']]);
  assert.equal(described.index.bar.label, '5,812,440 of 5,812,443 pieces embedded, 0 waiting, 3 found by words only');
  assert.equal(barWidth(described.index.bar.share), '1000', 'three of 5.8 million are less than a tenth of a unit of the bar');
  assert.equal(barWidth(0.31), '310');
});
test('unverified: the warning chip and since when there was no answer; the bound manifest stays', () => {
  const summary = edited(CHRONICLE.summary, value => { value.embedding.identity = { state: 'unverified', since: '2026-12-05T13:40:00Z' }; });
  const described = describeSummary(summary, null, 'chronicle'), [card] = described.cards;
  assert.deepEqual([card.state, card.chip.text, card.chip.variant, card.title], ['unreachable', 'Not reachable', 'warn', 'EmbeddingGemma 2']);
  assert.equal(fact(card, 'Identity'), 'Reported by the serviceno answer since 2026-12-05 13:40 UTC (<identity>)');
  assert.equal(described.ages.identity, '20 min');
  assert.deepEqual(described.notices, []);
});
test('the hold: a warning with both manifests above the parts, the card keeps the bound one', () => {
  const described = describeSummary(HELD.summary, null, 'haystack'), [card] = described.cards, [notice] = described.notices;
  assert.deepEqual([card.state, card.chip.text, card.chip.variant, card.chip.icon], ['other', 'Service reports another model', 'warn', 'alert']);
  assert.equal(fact(card, 'Vector'), '768 dimensions · cosine', 'the manifest the index was built with');
  assert.equal(fact(card, 'Identity'), 'Reported by the serviceanother model since 2026-12-05 11:48 UTC');
  assert.deepEqual([notice.kind, notice.variant, notice.role, notice.title], ['hold', 'warn', 'alert', 'The embedding service reports another model than this index was built with']);
  assert.deepEqual(notice.rows.map(row => [row.term, texts(row.pieces)]), [
    ['Reported now', 'EmbeddingGemma 2 · 914f7f89…:vllm-0.33.0:bf16:text-only:8192:mean · 256 of 768 dimensions · since 2026-12-05 11:48 UTC (<hold> ago)'],
    ['Index built with', 'EmbeddingGemma 2 · 914f7f89…:vllm-0.32.0:bf16:text-only:8192:mean · 768 dimensions · in use since 2026-11-26 10:05 UTC']
  ]);
  assert.equal(described.ages.hold, '2 h 12 min');
  assert.deepEqual(notice.paragraphs.map(texts), ['Nothing is embedded, and semantic and hybrid search are paused, until the server is restarted. Word search continues.',
    'A restart takes the reported model into use and embeds all 421 records again. If the change of the service was not intended, put the earlier model back: the index then continues as it is.']);
  assert.equal(described.index.figures[0].text, ' records embedded with the model the index was built with');
  assert.deepEqual([described.index.figures[1].status, described.index.figures[1].count], ['neutral', '9']);
});
test('a model change being worked off: the notice needs `rebuilding`; its rate comes from the hour\'s history', () => {
  const described = describeSummary(CHANGE.summary, CHANGE.history['1h'], 'chronicle'), notice = described.index.notice;
  assert.equal(described.rebuilding, true);
  assert.deepEqual([notice.kind, notice.variant, notice.role, notice.title], ['change', 'info', 'status', 'The embedding model changed: every piece is being embedded again']);
  assert.deepEqual(notice.paragraphs.map(texts), ['Since 2026-12-04 22:00 UTC (<change> ago) the index is built with EmbeddingGemma 2 at 256 of 768 dimensions on vLLM 0.33.0. Before, it was 768 dimensions on vLLM 0.32.0; the weights are the same (914f7f89).']);
  assert.equal(described.ages.change, '16 h');
  assert.equal(texts(notice.progress.line), '1,801,857 of 5,812,443 pieces embedded again · 31 %');
  assert.equal(notice.progress.pace, '1,880 pieces per minute over the last hour · about 36 h left at this rate');
  assert.deepEqual([notice.progress.bar.label, barWidth(notice.progress.bar.share), notice.progress.bar.done], ['1,801,857 of 5,812,443 pieces embedded again, 31 per cent', '310', 'bar-again']);
  assert.deepEqual(notice.after.map(texts), ['A semantic or hybrid search for a text is refused while a session that you can read is waiting to be embedded again; word search is not affected. A piece counted as found by words only is not waited for: no search finds it by its meaning, and word search finds it, until it is embedded again.']);
  assert.equal(described.index.bar, null, 'the one bar is the notice\'s');
  assert.deepEqual(described.earlier.rows.map(row => row.embedded), ['5,811,960', '5,204,118']);
  // Without the member the same answer shows no notice: nothing is derived in its place.
  const steady = describeSummary(edited(CHANGE.summary, value => { delete value.embedding.rebuilding; }), CHANGE.history['1h'], 'chronicle');
  assert.deepEqual([steady.rebuilding, steady.index.notice], [false, null]);
  assert.notEqual(steady.index.bar, null);
});
test('the rate of a change: neither a rate nor a time left where the hour has fewer than two readings or the count did not grow', () => {
  const pace = history => describeSummary(CHANGE.summary, history, 'chronicle').index.notice.progress.pace;
  assert.equal(pace(null), null, 'the hour is not read yet');
  assert.equal(pace(edited(CHANGE.history['1h'], value => { value.index.embedded = value.index.embedded.map((count, index) => (index === 59 ? count : null)); })), null, 'one reading');
  assert.equal(pace(edited(CHANGE.history['1h'], value => { value.index.embedded = value.index.embedded.map(() => 1_801_857); })), null, 'no growth');
  assert.equal(pace(edited(CHANGE.history['1h'], value => { value.index.embedded = value.index.embedded.map(() => null); })), null, 'no reading');
  // One more piece in the hour: the rate would read "0 pieces per minute" beside a time left of centuries.
  assert.equal(pace(edited(CHANGE.history['1h'], value => { value.index.embedded = value.index.embedded.map((_, index) => (index === 59 ? 1_801_857 : 1_801_856)); })), null, 'a rate that reads 0');
  assert.equal(pace(edited(CHANGE.history['1h'], value => { value.index.embedded = value.index.embedded.map((_, index) => 1_801_857 - (59 - index)); })), '1 piece per minute over the last hour · about 2785 d left at this rate', 'one a minute is a rate, of one piece');
  // Readings of the last 20 minutes only: the rate is of those minutes and says so.
  assert.equal(pace(edited(CHANGE.history['1h'], value => { value.index.embedded = value.index.embedded.map((count, index) => (index < 39 ? null : count)); })), '1,880 pieces per minute over the last 20 minutes · about 36 h left at this rate');
  const done = describeSummary(edited(CHANGE.summary, value => { value.index.embedded = value.index.sources; }), CHANGE.history['1h'], 'chronicle').index.notice.progress;
  assert.deepEqual([texts(done.line), done.pace], ['5,812,443 of 5,812,443 pieces embedded again · 100 %', '1,880 pieces per minute over the last hour']);
});
test('"what changed" of a change: the two manifests\' differences; with a declared identity no runtime and no weights', () => {
  const sentence = summary => texts(describeSummary(summary, null, 'chronicle').index.notice.paragraphs[0]);
  const others = edited(CHANGE.summary, value => { value.embedding.earlier[0].manifest.details.weights = 'a'.repeat(64); });
  assert.match(sentence(others), /Before, it was 768 dimensions on vLLM 0\.32\.0; the weights are others\.$/);
  const declared = edited(CHANGE.summary, value => { value.embedding.manifest.details = null; value.embedding.earlier[0].manifest.details = null; value.embedding.source = 'declared'; value.embedding.identity = { state: 'declared' }; });
  assert.equal(sentence(declared), 'Since 2026-12-04 22:00 UTC (<change> ago) the index is built with embeddinggemma-2 at 256 dimensions. Before, it was 768 dimensions.');
  const otherModel = edited(CHANGE.summary, value => { value.embedding.earlier[0].manifest.model = 'example/earlier'; value.embedding.earlier[0].manifest.details.name = 'Earlier Model'; });
  assert.match(sentence(otherModel), /Before, it was Earlier Model at 768 dimensions on vLLM 0\.32\.0;/);
  const first = edited(CHANGE.summary, value => { value.embedding.earlier = []; });
  assert.equal(sentence(first), 'Since 2026-12-04 22:00 UTC (<change> ago) the index is built with EmbeddingGemma 2 at 256 of 768 dimensions on vLLM 0.33.0.');
});
test('an adoption of another id, or none: a notice, and no "In use since" that is another manifest\'s', () => {
  const OTHER = 'f'.repeat(64);
  const elsewhere = describeSummary(edited(CHRONICLE.summary, value => { value.embedding.adopted = { id: OTHER, source: 'reported', at: '2026-12-04T22:00:00Z' }; }), null, 'chronicle');
  assert.deepEqual(elsewhere.notices.map(notice => [notice.kind, notice.variant, notice.role, texts(notice.paragraphs[0])]),
    [['elsewhere', 'neutral', 'status', 'Manifest ffffffff…ffff is in use since 2026-12-04 22:00 UTC; this process serves 7ccc2058…0012 until it is restarted.']]);
  assert.equal(fact(elsewhere.cards[0], 'In use since'), null);
  const none = describeSummary(edited(CHRONICLE.summary, value => { value.embedding.adopted = null; }), null, 'chronicle');
  assert.deepEqual(none.notices, []);
  assert.equal(fact(none.cards[0], 'In use since'), null);
  assert.equal(fact(none.cards[0], 'Manifest'), '7ccc2058…0012');
});
test('an index not read yet, earlier models without a count, and more than the answer shows', () => {
  const unread = describeSummary(edited(HAYSTACK.summary, value => { value.index = null; }), null, 'haystack');
  assert.deepEqual([unread.index.missing, unread.index.figures, unread.index.bar], ['The index has not been read yet.', null, null]);
  assert.equal(unread.earlier.none, 'No earlier model: this index has been built with one model since the first was recorded.');
  const bare = describeSummary(edited(CHRONICLE.summary, value => { delete value.embedding.earlier[0].embedded; value.embedding.earlierTruncated = true; }), null, 'chronicle');
  assert.deepEqual([bare.earlier.rows[0].embedded, bare.earlier.none, bare.earlier.truncated, bare.earlier.unit], [null, null, 'The 1 most recent are shown; the index has had more.', 'Pieces']);
  const empty = describeSummary(edited(HAYSTACK.summary, value => { value.index = { minute: value.index.minute, sources: 0, embedded: 0, pending: 0, failed: 0 }; }), null, 'haystack');
  assert.equal(barWidth(empty.index.bar.share), '0');
});
// The line under Chronicle's figures as the page shows it: the figure's words, set strong, then what holds of the
// conversations that the figure counts. It names the model at two places, by the words of the first figure.
const wordsOnlyLine = model => `Found by words only: these conversations' published pieces are not embedded with ${model}, and the refusal after a model change does not wait for them, `
  + `for example because their indexing failed, or because they changed or were retried and are queued or running again. Search here does not find them by meaning until they are published with ${model}. For your own failed jobs, see Activity.`;
const WORDS_ONLY_LINE = wordsOnlyLine('this model');
test('Chronicle\'s third figure is "found by words only": amber above 0 and idle at 0, with one line under the figures that says what it counts, only while it is above 0', () => {
  const steady = describeSummary(CHRONICLE.summary, null, 'chronicle').index;
  assert.deepEqual([steady.figures[2].status, steady.figures[2].count, steady.figures[2].text], ['warn', '3', ' found by words only']);
  assert.equal(steady.bar.label, '5,812,440 of 5,812,443 pieces embedded, 0 waiting, 3 found by words only');
  assert.equal(texts(steady.hint), WORDS_ONLY_LINE);
  assert.deepEqual(steady.hint[0], { t: 'strong', text: 'Found by words only:' }, 'the figure\'s words are set strong');
  // During a change the one bar is the notice's; the figures stand under the notice, and the line under the figures.
  const changing = describeSummary(CHANGE.summary, CHANGE.history['1h'], 'chronicle').index;
  assert.deepEqual([changing.figures[2].status, changing.figures[2].count, changing.figures[2].text, changing.bar], ['warn', '3', ' found by words only', null]);
  // The second figure, which is above 0 during the change, keeps its status: `warn` is the third figure's alone.
  assert.deepEqual([changing.figures[1].status, changing.figures[1].count, changing.figures[1].text], ['neutral', '4,010,583', ' waiting']);
  assert.equal(texts(changing.hint), WORDS_ONLY_LINE);
  // At 0 the figure is idle under the same words, and nothing stands for the line.
  const none = describeSummary(edited(CHRONICLE.summary, value => { value.index.embedded = value.index.sources; value.index.failed = 0; }), null, 'chronicle').index;
  assert.deepEqual([none.figures[2].status, none.figures[2].count, none.figures[2].text], ['idle', '0', ' found by words only']);
  assert.equal(none.bar.label, '5,812,443 of 5,812,443 pieces embedded, 0 waiting, 0 found by words only');
  assert.equal(none.hint, null);
  // An index that was not read has no figures and no line.
  const unread = describeSummary(edited(CHRONICLE.summary, value => { value.index = null; }), null, 'chronicle').index;
  assert.deepEqual([unread.figures, unread.hint], [null, null]);
});
test('Chronicle\'s line names the model by the words of the first figure, at both of its places: "this model", and during a hold "the model the index was built with"', () => {
  const steady = describeSummary(CHRONICLE.summary, null, 'chronicle').index;
  assert.equal(steady.figures[0].text, ' pieces embedded with this model');
  assert.equal(texts(steady.hint), 'Found by words only: these conversations\' published pieces are not embedded with this model, and the refusal after a model change does not wait for them, '
    + 'for example because their indexing failed, or because they changed or were retried and are queued or running again. Search here does not find them by meaning until they are published with this model. For your own failed jobs, see Activity.');
  // The service reports another model than the bound one: the page names two models, and the figure says which it counts by.
  const held = describeSummary(edited(CHRONICLE.summary, value => { value.embedding.identity = { state: 'changed', since: '2026-12-05T13:58:00Z', reported: value.embedding.earlier[0].manifest }; }), null, 'chronicle');
  assert.deepEqual([held.notices.map(notice => notice.kind), held.index.figures[2].count], [['hold'], '3'], 'a hold, and a third count above 0');
  assert.equal(held.index.figures[0].text, ' pieces embedded with the model the index was built with');
  assert.equal(texts(held.index.hint), 'Found by words only: these conversations\' published pieces are not embedded with the model the index was built with, and the refusal after a model change does not wait for them, '
    + 'for example because their indexing failed, or because they changed or were retried and are queued or running again. Search here does not find them by meaning until they are published with the model the index was built with. For your own failed jobs, see Activity.');
  assert.equal(texts(held.index.hint).includes('this model'), false, 'neither place keeps the other words');
  // Another dashboard in a hold has the figure's held words and still no line.
  const other = describeSummary(edited(HELD.summary, value => { value.index.failed = 2; value.index.sources += 2; }), null, 'haystack').index;
  assert.deepEqual([other.figures[0].text, other.figures[2].status, other.figures[2].text, other.hint], [' records embedded with the model the index was built with', 'danger', ' failed', null]);
});
test('the other dashboards keep "failed": red above 0, idle at 0, and no line under the figures', () => {
  const some = MANURE.summary, none = HAYSTACK.summary;
  assert.deepEqual([some.index.failed, none.index.failed], [2, 0], 'the mockups\' pages: one with two failed, one with none');
  for (const [app, unit] of [['haystack', 'records'], ['manure', 'artifacts'], ['blabber', 'messages']]) {
    const above = describeSummary(some, null, app).index, zero = describeSummary(none, null, app).index;
    assert.deepEqual([above.figures[2].status, above.figures[2].count, above.figures[2].text], ['danger', '2', ' failed'], app);
    assert.equal(above.bar.label, `18,262 of 18,264 ${unit} embedded, 0 waiting, 2 failed`, app);
    assert.deepEqual([zero.figures[2].status, zero.figures[2].count, zero.figures[2].text], ['idle', '0', ' failed'], app);
    assert.equal(zero.bar.label, `412 of 412 ${unit} embedded, 0 waiting, 0 failed`, app);
    assert.deepEqual([above.hint, zero.hint], [null, null], `${app}: no line`);
  }
  // Nor during a change, where the notice of such a dashboard has no sentence of its own either.
  const changing = describeSummary(CHANGE.summary, CHANGE.history['1h'], 'haystack').index;
  assert.deepEqual([changing.figures[2].status, changing.figures[2].count, changing.figures[2].text, changing.hint, changing.notice.after], ['danger', '3', ' failed', null, []]);
});
test('an answer that only aged has the structure of the one before; one whose index moved has not', () => {
  const first = describeSummary(CHRONICLE.summary, null, 'chronicle');
  const later = describeSummary(edited(CHRONICLE.summary, value => { value.at = '2026-12-05T14:00:30Z'; }), null, 'chronicle');
  assert.equal(later.structure, first.structure);
  assert.deepEqual([first.ages.identity, later.ages.identity], ['12 s', '42 s']);
  const moved = describeSummary(edited(CHRONICLE.summary, value => { value.index.pending = 5; }), null, 'chronicle');
  assert.notEqual(moved.structure, first.structure);
});
test('a dashboard the view has no words for is a host\'s mistake', () => {
  assert.throws(() => describeSummary(CHRONICLE.summary, null, 'elsewhere'), /names no dashboard/);
});

// ---------------------------------------------------------------------------------------------
// The history: the selection, the tiles, the charts and their tables

const ALL = { role: 'embedding', purpose: 'all' };
const sumOf = values => values.reduce((total, value) => total + value, 0);
const chartOf = (described, id) => described.charts.find(chart => chart.id === id);
test('"Calls" chooses the entry: `all`, a purpose, the role\'s only entry where there is no `all`, or none', () => {
  const day = CHRONICLE.history['24h'];
  assert.equal(entryOf(day, 'embedding', 'all').purpose, 'all');
  assert.equal(entryOf(day, 'embedding', 'queries').purpose, 'queries');
  assert.equal(entryOf(HAYSTACK.history['1h'], 'embedding', 'all').purpose, 'queries', 'one purpose only: it is the role\'s all');
  assert.equal(entryOf(HAYSTACK.history['1h'], 'embedding', 'documents'), null);
  assert.equal(entryOf(HELD.history['1h'], 'embedding', 'all'), null);
  assert.equal(entryOf(day, 'annotation', 'all'), null);
  const documents = describeHistory(HAYSTACK.history['1h'], { role: 'embedding', purpose: 'documents' }, 'haystack');
  assert.deepEqual(documents.tiles.map(tile => [tile.label, tile.value, tile.note]).slice(0, 2), [['Calls', '0', 'documents'], ['Texts', '0', 'nothing was sent']]);
  assert.deepEqual(documents.charts.slice(0, 3).map(chart => chart.empty), ['No calls in this range.', 'No calls in this range.', 'No calls in this range.']);
  assert.throws(() => describeHistory(day, { role: 'embedding', purpose: 'mcp-test' }, 'chronicle'), /No such selection/);
});
test('the tiles of a range with calls: the mockups\' figures; the number in flight only where the entry has one', () => {
  const day = describeHistory(CHRONICLE.history['24h'], ALL, 'chronicle');
  assert.deepEqual(day.tiles.map(tile => [tile.label, tile.value, tile.unit, tile.note]), [
    ['Calls', '37,511', null, 'documents and queries'], ['Texts', '408,786', null, '10.9 per completed call on average'], ['Median', '39', 'ms', 'per call, over the range'],
    ['95th percentile', '210', 'ms', 'per call, over the range'], ['Failed', '0.21', '%', '78 of 37,511 calls'], ['Busiest minute', '65', 'calls', 'Dec 5 10:47 UTC']
  ]);
  assert.equal(day.span, 'From 2026-12-04 14:00 to 2026-12-05 14:00 UTC.');
  assert.equal(day.foot, 'Measured by this service at its own client: a time includes the network and the wait for a free slot. One point is 5 minutes.');
  const hour = describeHistory(HAYSTACK.history['1h'], { role: 'embedding', purpose: 'queries' }, 'haystack');
  assert.deepEqual(hour.tiles.map(tile => [tile.label, tile.value, tile.unit, tile.note]), [
    ['Calls', '194', null, 'queries'], ['Texts', '194', null, '1.0 per completed call on average'], ['Median', '21', 'ms', 'per call, over the range'],
    ['95th percentile', '45', 'ms', 'per call, over the range'], ['Failed', '0', '%', '0 of 194 calls'], ['Busiest minute', '7', 'calls', 'Dec 5 13:22 UTC · at most 2 in flight']
  ]);
  assert.equal(hour.span, 'From 2026-12-05 13:00 to 14:00 UTC.');
  assert.match(hour.foot, /One point is 1 minute\.$/);
  // A range read from hours knows the hour that held the busiest minute, not the minute.
  const week = describeHistory(MANURE.history['7d'], ALL, 'manure');
  assert.deepEqual(week.tiles[5], { label: 'Busiest minute', value: '16', unit: 'calls', note: 'in the hour from Dec 2 10:00 UTC' });
  assert.match(week.foot, /One point is 1 hour\.$/);
  // None named for a range that has calls: the tile says so, and gives no "0 calls" at a time.
  const none = describeHistory(edited(MANURE.history['7d'], value => { for (const entry of value.calls) entry.range.busiest = null; }), ALL, 'manure');
  assert.deepEqual(none.tiles[5], { label: 'Busiest minute', value: '–', unit: null, note: 'not known' });
  assert.equal(none.tiles[0].value, '3,207');
});
test('a busiest minute is of at least one call and of its range\'s unit: a minute for 1 h and 24 h, an hour for 7 d and 30 d; another is no answer of version 1', async () => {
  assert.deepEqual(Object.fromEntries(Object.entries(RANGE_SHAPES).map(([range, shape]) => [range, shape.busiestSeconds])), { '1h': 60, '24h': 60, '7d': 3600, '30d': 3600 });
  const reasonOf = async (range, answer, busiest) => {
    const { fetch } = fakeFetch(reply(200, edited(answer, value => { value.calls[0].range.busiest = busiest; })));
    const cause = await client(fetch).history(range, never()).then(() => null, failure => failure);
    return cause === null ? null : cause.reason;
  };
  const week = MANURE.history['7d'], day = CHRONICLE.history['24h'], at = '2026-12-02T10:00:00Z';
  assert.equal(await reasonOf('7d', week, { calls: 16, from: at, seconds: 3600 }), null);
  assert.equal(await reasonOf('7d', week, null), null);
  // The plane answers null where no call ended: a busiest minute of no call is not its answer.
  assert.equal(await reasonOf('7d', week, { calls: 0, from: at, seconds: 3600 }), 'calls[0].range.busiest');
  // A unit that is not the range's: a second (which no sentence of the tile has words for), a minute of a week, an hour of a day.
  assert.equal(await reasonOf('7d', week, { calls: 16, from: at, seconds: 1 }), 'calls[0].range.busiest');
  assert.equal(await reasonOf('7d', week, { calls: 16, from: at, seconds: 60 }), 'calls[0].range.busiest');
  assert.equal(await reasonOf('24h', day, { calls: 16, from: at, seconds: 3600 }), 'calls[0].range.busiest');
  assert.equal(await reasonOf('24h', day, { calls: 16, from: at, seconds: 60 }), null);
});
// ---------------------------------------------------------------------------------------------
// The annotation model's calls (the mockups' page 7)

const OF_ANNOTATION = { role: 'annotation', purpose: 'all' };
const PURPOSE_NOTES = { 'embedding/all': 'documents and queries', 'annotation/all': 'annotation and MCP test', 'annotation/annotation': 'annotation', 'annotation/mcp-test': 'MCP test' };
const tilesAs = described => described.tiles.map(tile => [tile.label, tile.value, tile.unit, tile.note]);
test('the annotation model\'s calls: tokens where an embedding call has texts, summed of input and output; the two purposes; the index as it is', () => {
  const answer = ANNOTATION.history['24h'], all = entryOf(answer, 'annotation', 'all');
  assert.deepEqual([all.range.inputTokens, all.range.outputTokens, all.range.usageCalls, all.range.completed], [117_443_535, 18_607_046, 15_210, 15_210], 'the page\'s data');
  const day = describeHistory(answer, OF_ANNOTATION, 'chronicle');
  // 136,050,581 tokens; every completed call reported its tokens, so the average is over the 15,210 completed calls
  // (8,944.8), not over the 15,368 that ended, of which 158 failed and sent no report.
  assert.deepEqual(tilesAs(day), [
    ['Calls', '15,368', null, 'annotation and MCP test'], ['Tokens', '136.1', 'M', 'input and output · 8,945 per completed call on average'], ['Median', '3,402', 'ms', 'per call, over the range'],
    ['95th percentile', '8,940', 'ms', 'per call, over the range'], ['Failed', '1.03', '%', '158 of 15,368 calls'], ['Busiest minute', '21', 'calls', 'Dec 4 14:22 UTC']
  ]);
  assert.deepEqual(tilesAs(describeHistory(answer, { role: 'annotation', purpose: 'annotation' }, 'chronicle')).filter((_, index) => [0, 1, 5].includes(index)),
    [['Calls', '14,485', null, 'annotation'], ['Tokens', '127.9', 'M', 'input and output · 8,926 per completed call on average'], ['Busiest minute', '20', 'calls', 'Dec 4 14:22 UTC · at most 4 in flight']]);
  assert.deepEqual(tilesAs(describeHistory(answer, { role: 'annotation', purpose: 'mcp-test' }, 'chronicle')).filter((_, index) => [0, 1, 5].includes(index)),
    [['Calls', '883', null, 'MCP test'], ['Tokens', '8.2', 'M', 'input and output · 9,245 per completed call on average'], ['Busiest minute', '1', 'call', 'Dec 4 14:22 UTC · at most 1 in flight']]);
  // Throughput is tokens a second, input and output together, of each point's recorded seconds.
  const throughput = chartOf(day, 'throughput');
  assert.deepEqual([throughput.unit, throughput.legend, throughput.label, throughput.table.columns],
    ['tokens per second', [{ sample: 'area', label: 'Input and output tokens' }], 'Throughput in tokens per second, input and output together. The same figures are in the table Data below.', ['5 minutes from', 'Calls', 'Reported', 'Tokens', 'Per second']]);
  assert.equal(throughput.series[0].values[7], (all.inputTokens[7] + all.outputTokens[7]) / 300);
  assert.deepEqual(throughput.table.rows()[287 - 7].cells.slice(1), [formatCount(all.usageCalls[7]), formatCount(all.inputTokens[7] + all.outputTokens[7]), formatRate((all.inputTokens[7] + all.outputTokens[7]) / 300)]);
  // Latency and Failures are of this role's calls; what waits is the index's, whatever is chosen.
  assert.equal(chartOf(day, 'latency').series[2].values[0], all.total.p50[0] / 1000);
  assert.equal(sumOf(chartOf(day, 'failures').series.flatMap(stack => stack.values)), 158);
  const embedding = describeHistory(answer, ALL, 'chronicle');
  assert.deepEqual(chartOf(day, 'backlog'), { ...chartOf(embedding, 'backlog'), table: chartOf(day, 'backlog').table });
  assert.deepEqual(chartOf(day, 'backlog').table.rows(), chartOf(embedding, 'backlog').table.rows());
  // The same answer with "Embedding" chosen is page 1.
  assert.deepEqual(tilesAs(embedding), tilesAs(describeHistory(CHRONICLE.history['24h'], ALL, 'chronicle')));
  assert.throws(() => describeHistory(answer, { role: 'annotation', purpose: 'documents' }, 'chronicle'), /No such selection/);
});
test('tokens are what the calls reported: a call without a report is in no sum and in no average, and a point whose calls reported nothing has no number of tokens', () => {
  const answer = ANNOTATION.history['24h'];
  const silent = [100, 101];
  // In two points no call reported its tokens; in the range 400 completed calls did not.
  const partial = edited(answer, value => {
    for (const entry of value.calls.filter(item => item.role === 'annotation')) {
      for (const index of silent) { entry.range.inputTokens -= entry.inputTokens[index]; entry.range.outputTokens -= entry.outputTokens[index]; entry.range.usageCalls -= entry.usageCalls[index]; entry.inputTokens[index] = 0; entry.outputTokens[index] = 0; entry.usageCalls[index] = 0; }
    }
  });
  const all = entryOf(partial, 'annotation', 'all'), described = describeHistory(partial, OF_ANNOTATION, 'chronicle');
  assert.ok(all.completed[100] > 0 && all.range.usageCalls < all.range.completed);
  const tokens = all.range.inputTokens + all.range.outputTokens;
  assert.deepEqual(described.tiles[1], { label: 'Tokens', value: (tokens / 1e6).toFixed(1), unit: 'M', note: `input and output · ${formatCount(tokens / all.range.usageCalls)} per reporting call on average` });
  // The chart says whose tokens these are, and its table has the calls that reported beside the calls of each row.
  assert.deepEqual(chartOf(described, 'throughput').legend, [{ sample: 'area', label: 'Input and output tokens of the calls that reported their tokens' }]);
  assert.deepEqual(chartOf(described, 'throughput').table.rows()[287 - 99].cells.slice(0, 2), [formatCount(all.completed[99] + sumOf(Object.values(all.failed).map(values => values[99]))), formatCount(all.usageCalls[99])]);
  const throughput = chartOf(described, 'throughput');
  assert.deepEqual(throughput.series[0].values.slice(99, 103).map(value => value === null), [false, true, true, false], 'not known is not zero: the area breaks');
  assert.deepEqual(throughput.table.rows()[287 - 100], { time: 'Dec 4 22:20', cells: [formatCount(all.completed[100] + sumOf(Object.values(all.failed).map(values => values[100]))), '0', '–', '–'], note: null });
  // A point in which no call completed sent no tokens: that is a number.
  const idle = edited(answer, value => { for (const entry of value.calls.filter(item => item.role === 'annotation')) { for (const member of ['completed', 'inputTokens', 'outputTokens', 'usageCalls']) entry[member][50] = 0; } });
  assert.equal(chartOf(describeHistory(idle, OF_ANNOTATION, 'chronicle'), 'throughput').series[0].values[50], 0);
  // No call of the range reported: no sum, no average, and the chart says why it is empty.
  const none = edited(answer, value => { for (const entry of value.calls.filter(item => item.role === 'annotation')) { for (const member of ['inputTokens', 'outputTokens', 'usageCalls']) { entry[member] = entry[member].map(() => 0); entry.range[member] = 0; } } });
  const unreported = describeHistory(none, OF_ANNOTATION, 'chronicle');
  assert.deepEqual(unreported.tiles[1], { label: 'Tokens', value: '–', unit: null, note: 'no call reported its tokens' });
  assert.deepEqual([chartOf(unreported, 'throughput').empty, chartOf(unreported, 'throughput').label, chartOf(unreported, 'latency').empty], ['No call reported its tokens in this range.', 'Throughput: no call reported its tokens in this range', null]);
});
test('the tile "Tokens": whole below a million, in millions with one decimal from there; a range of the role without calls', () => {
  const sized = (input, output) => describeHistory(edited(ANNOTATION.history['24h'], value => { const entry = value.calls.find(item => item.role === 'annotation' && item.purpose === 'all'); entry.range.inputTokens = input; entry.range.outputTokens = output; }), OF_ANNOTATION, 'chronicle').tiles[1];
  assert.deepEqual([sized(900_000, 99_999).value, sized(900_000, 99_999).unit], ['999,999', null]);
  assert.deepEqual([sized(900_000, 100_000).value, sized(900_000, 100_000).unit], ['1.0', 'M']);
  assert.deepEqual([sized(1_360_000_000, 549_999).value, sized(1_360_000_000, 549_999).unit], ['1,360.5', 'M']);
  // The annotation model is there and the range has no entry of its role (no annotation call was made in it).
  const without = describeHistory(CHRONICLE.history['24h'], OF_ANNOTATION, 'chronicle');
  assert.deepEqual(tilesAs(without), [['Calls', '0', null, 'annotation and MCP test'], ['Tokens', '0', null, 'nothing was sent'], ['Median', '–', null, 'no calls'], ['95th percentile', '–', null, 'no calls'], ['Failed', '–', null, 'no calls'], ['Busiest minute', '–', null, 'no calls']]);
  assert.deepEqual(without.charts.map(chart => chart.empty), ['No calls in this range.', 'No calls in this range.', 'No calls in this range.', null]);
  assert.equal(chartOf(without, 'throughput').unit, 'tokens per second');
});
// The annotation entries of the page's answer with nothing counted, for a case to put its own numbers in.
function emptied(value) {
  for (const entry of value.calls.filter(item => item.role === 'annotation')) {
    for (const member of ['completed', 'cancelled', 'inputTokens', 'outputTokens', 'usageCalls']) { entry[member] = entry[member].map(() => 0); entry.range[member] = 0; }
    if (entry.inFlightMax !== undefined) { entry.inFlightMax = entry.inFlightMax.map(() => 0); entry.range.inFlightMax = 0; }
    entry.failed = {}; entry.range.failed = {}; entry.range.busiest = null;
    for (const histogram of ['wait', 'request', 'total']) { entry[histogram].count = entry[histogram].count.map(() => 0); entry.range[histogram].count = 0; for (const key of ['p50', 'p95', 'p99']) { entry[histogram][key] = entry[histogram][key].map(() => null); entry.range[histogram][key] = null; } }
  }
  return value.calls.find(item => item.role === 'annotation' && item.purpose === 'all');
}
test('token figures are decided by the token members, never by the completed calls: a call that ends while the recorder is drained has its numbers in two minutes', () => {
  // The review's reading: a minute that holds a call's report and tokens, whose completion was counted the minute before
  // and outside the range: (completed, usageCalls, inputTokens, outputTokens) = (0, 1, 120, 0), the range's only reading.
  const edge = describeHistory(edited(ANNOTATION.history['24h'], value => { const all = emptied(value); all.usageCalls[100] = 1; all.inputTokens[100] = 120; all.range.usageCalls = 1; all.range.inputTokens = 120; }), OF_ANNOTATION, 'chronicle');
  assert.deepEqual(tilesAs(edge).slice(0, 3), [['Calls', '0', null, 'annotation and MCP test'], ['Tokens', '120', null, 'input and output · 120 per reporting call on average'], ['Median', '–', null, 'no calls']]);
  assert.deepEqual([chartOf(edge, 'throughput').empty, chartOf(edge, 'throughput').series[0].values[100], chartOf(edge, 'throughput').series[0].values[99], chartOf(edge, 'latency').empty], [null, 120 / 300, 0, 'No calls in this range.']);
  // A range whose only call failed: a request was sent; nothing is known of tokens, and nothing of texts.
  const oneFailure = describeHistory(edited(ANNOTATION.history['24h'], value => { const all = emptied(value); all.failed = { 'model-http': all.completed.map((_, index) => (index === 100 ? 1 : 0)) }; all.range.failed = { 'model-http': 1 }; all.range.busiest = { calls: 1, from: '2026-12-04T22:21:00Z', seconds: 60 }; }), OF_ANNOTATION, 'chronicle');
  assert.deepEqual(tilesAs(oneFailure).filter((_, index) => [0, 1, 4, 5].includes(index)), [['Calls', '1', null, 'annotation and MCP test'], ['Tokens', '–', null, 'no completed calls'], ['Failed', '100.00', '%', '1 of 1 call'], ['Busiest minute', '1', 'call', 'Dec 4 22:21 UTC']]);
  assert.deepEqual([chartOf(oneFailure, 'throughput').empty, chartOf(oneFailure, 'failures').empty], ['No completed calls in this range.', null]);
  const texts = describeHistory(edited(HAYSTACK.history['1h'], value => { const [entry] = value.calls; entry.failed = { 'model-http': entry.completed.map((_, index) => (index === 5 ? 1 : 0)) }; entry.range.failed = { 'model-http': 1 }; for (const member of ['completed', 'texts']) { entry[member] = entry[member].map(() => 0); entry.range[member] = 0; } }), { role: 'embedding', purpose: 'queries' }, 'haystack');
  assert.deepEqual(tilesAs(texts)[1], ['Texts', '–', null, 'no completed calls']);
  // In a range with calls: a point with tokens and no completed call has its rate; one whose calls reported nothing has none.
  const points = describeHistory(edited(ANNOTATION.history['24h'], value => {
    const all = value.calls.find(item => item.role === 'annotation' && item.purpose === 'all');
    Object.assign(all.completed, { 50: 0, 51: 2, 52: 0 }); Object.assign(all.usageCalls, { 50: 1, 51: 0, 52: 0 }); Object.assign(all.inputTokens, { 50: 120, 51: 0, 52: 0 }); Object.assign(all.outputTokens, { 50: 30, 51: 0, 52: 0 });
  }), OF_ANNOTATION, 'chronicle');
  assert.deepEqual(chartOf(points, 'throughput').series[0].values.slice(50, 53), [150 / 300, null, 0]);
});
test('a count is a whole number of zero or more as a browser reads it: a sum beyond 2^53 is read and drawn; a fraction and a negative number are refused', async () => {
  const read = async edit => { const { fetch } = fakeFetch(reply(200, edited(ANNOTATION.history['24h'], edit))); return client(fetch).history('24h', never()).then(answer => answer, failure => failure); };
  const allOf = value => value.calls.find(item => item.role === 'annotation' && item.purpose === 'all');
  for (const sum of [2n ** 53n, 9007199254740993n, 9000000000000000000n]) {
    const answer = await read(value => { allOf(value).range.inputTokens = sum; allOf(value).inputTokens[10] = sum; });
    assert.equal(answer.version, 1, `a sum of ${sum} is read`);
    assert.equal(allOf(answer).range.inputTokens, Number(sum));
    assert.equal(allOf(answer).inputTokens[10], Number(sum));
    const described = describeHistory(answer, OF_ANNOTATION, 'chronicle');
    assert.equal(described.tiles[1].unit, 'M');
    assert.equal(layoutChart(chartOf(described, 'throughput'), WIDTH).areas.length, 1);
  }
  // Fractions cannot be represented, and a JS number which has already lost precision must not be sent.
  for (const invalid of [1.5, 2 ** 53]) await assert.rejects(read(value => { allOf(value).range.inputTokens = invalid; }));
  assert.equal((await read(value => { allOf(value).inputTokens[10] = -1; })).reason, 'calls[5].inputTokens');
});
test('a number of a point is null exactly in a gap: a null in a recorded point and a number in a gap are refused, so that nothing formats a null of a recorded point', async () => {
  const read = async (range, answer, edit) => { const { fetch } = fakeFetch(reply(200, edited(answer, edit))); return client(fetch).history(range, never()).then(() => null, failure => failure.reason); };
  const day = ANNOTATION.history['24h'];
  assert.deepEqual(day.covered.filter(minutes => minutes === 0), [], 'every point of the page\'s day is recorded');
  // Recorded points: each count series of an entry, and a histogram's count, refuse a null.
  for (const [where, put] of [['calls[5].usageCalls', entry => { entry.usageCalls[10] = null; }], ['calls[5].completed', entry => { entry.completed[10] = null; }], ['calls[5].inputTokens', entry => { entry.inputTokens[10] = null; }],
    ['calls[5].failed.model-timeout', entry => { entry.failed['model-timeout'][10] = null; }], ['calls[5].total.count', entry => { entry.total.count[10] = null; }]]) assert.equal(await read('24h', day, value => put(value.calls[5])), where);
  assert.equal(await read('24h', day, value => { value.calls[0].texts[10] = null; }), 'calls[0].texts');
  // A percentile is null without an observation, also in a recorded point.
  assert.equal(await read('24h', day, value => { for (const key of ['p50', 'p95', 'p99']) value.calls[5].total[key][10] = null; }), null);
  // A gap: every count of it is null, and a number there is refused.
  const gap = value => { value.covered[10] = 0; for (const entry of value.calls) { for (const member of ['completed', 'cancelled', 'texts', 'inputTokens', 'outputTokens', 'usageCalls']) if (entry[member] !== undefined) entry[member][10] = null; for (const values of Object.values(entry.failed)) values[10] = null; for (const histogram of ['wait', 'request', 'total']) for (const key of ['count', 'p50', 'p95', 'p99']) entry[histogram][key][10] = null; } };
  assert.equal(await read('24h', day, gap), null);
  assert.equal(await read('24h', day, value => { gap(value); value.calls[5].usageCalls[10] = 0; }), 'calls[5].usageCalls');
  assert.equal(await read('24h', day, value => { gap(value); value.calls[0].completed[10] = 3; }), 'calls[0].completed');
});
test('a count is at most 2^63, the largest a server\'s number holds: beyond it the answer is refused, and no sum of two counts overflows', async () => {
  const read = async edit => { const { fetch } = fakeFetch(reply(200, edited(ANNOTATION.history['24h'], edit))); return client(fetch).history('24h', never()).then(() => null, failure => failure.reason); };
  // The maximum signed i64 rounds to 2^63 only in the browser's presentation, never on the wire.
  const largest = 2n ** 63n - 1n;
  assert.equal(await read(value => { value.calls[5].range.inputTokens = largest; value.calls[5].range.outputTokens = largest; }), null);
  await assert.rejects(read(value => { value.calls[5].range.inputTokens = 1e308; }));
  await assert.rejects(read(value => { value.calls[5].outputTokens[10] = 2 ** 64; }));
  await assert.rejects(read(value => { value.calls[5].range.inputTokens = largest + 1n; }));
  assert.equal(Number.isFinite(2 ** 63 + 2 ** 63), true);
});
test('an annotation entry with calls in flight only, and a point with tokens and no reporting call', () => {
  // Calls were started and none ended in the range: the entry is there, with nothing counted but the number in flight.
  const flying = describeHistory(edited(ANNOTATION.history['24h'], value => { emptied(value); for (const entry of value.calls.filter(item => item.role === 'annotation' && item.inFlightMax !== undefined)) { entry.inFlightMax[100] = 2; entry.range.inFlightMax = 2; } }), OF_ANNOTATION, 'chronicle');
  assert.deepEqual(tilesAs(flying), [['Calls', '0', null, 'annotation and MCP test'], ['Tokens', '0', null, 'nothing was sent'], ['Median', '–', null, 'no calls'], ['95th percentile', '–', null, 'no calls'], ['Failed', '–', null, 'no calls'], ['Busiest minute', '–', null, 'no calls']]);
  assert.deepEqual(flying.charts.map(chart => chart.empty), ['No calls in this range.', 'No calls in this range.', 'No calls in this range.', null]);
  // The split of a minute's edge the other way round: the tokens are in the point, the count of the call that reported them is not.
  const split = describeHistory(edited(ANNOTATION.history['24h'], value => { const all = value.calls[5]; all.completed[60] = 0; all.usageCalls[60] = 0; all.inputTokens[60] = 120; all.outputTokens[60] = 40; all.completed[61] = 3; all.usageCalls[61] = 0; all.inputTokens[61] = 0; all.outputTokens[61] = 90; }), OF_ANNOTATION, 'chronicle');
  const throughput = chartOf(split, 'throughput');
  assert.deepEqual(throughput.series[0].values.slice(60, 62), [160 / 300, 90 / 300]);
  assert.deepEqual(throughput.table.rows()[287 - 60].cells.slice(1), ['0', '160', formatRate(160 / 300)]);
});
test('"All" of a role of which one purpose has readings is that purpose\'s entry, with its number in flight', () => {
  const one = edited(ANNOTATION.history['24h'], value => { value.calls = value.calls.filter(item => item.role !== 'annotation' || item.purpose === 'mcp-test'); });
  assert.deepEqual(one.calls.filter(item => item.role === 'annotation').map(item => item.purpose), ['mcp-test']);
  const described = describeHistory(one, OF_ANNOTATION, 'chronicle');
  assert.deepEqual([described.tiles[0], described.tiles[5]], [{ label: 'Calls', value: '883', unit: null, note: 'annotation and MCP test' }, { label: 'Busiest minute', value: '1', unit: 'call', note: 'Dec 4 14:22 UTC · at most 1 in flight' }]);
  assert.deepEqual(tilesAs(describeHistory(one, { role: 'annotation', purpose: 'annotation' }, 'chronicle')).map(tile => tile[1]), ['0', '0', '–', '–', '–', '–']);
});
test('every figure and every chart of a selection is of that selection\'s entry: four entries that differ in each', () => {
  // The page's answer with each entry given numbers of its own: other times, other failures, another busiest minute.
  const answer = edited(ANNOTATION.history['24h'], value => {
    value.calls.forEach((entry, at) => {
      const factor = at + 2;
      for (const key of ['p50', 'p95', 'p99']) { entry.total[key] = entry.total[key].map(micros => (micros === null ? null : micros + at * 1000)); entry.range.total[key] += at * 1000; }
      entry.failed = { 'model-busy': entry.completed.map((_, index) => (index === 20 + at ? factor : 0)) }; entry.range.failed = { 'model-busy': factor };
      entry.range.busiest = { calls: 30 + at, from: `2026-12-05T0${at}:1${at}:00Z`, seconds: 60 };
    });
  });
  const selections = [['embedding', 'all', 2], ['annotation', 'all', 5], ['annotation', 'annotation', 3], ['annotation', 'mcp-test', 4]];
  const seen = new Set();
  for (const [role, purpose, at] of selections) {
    const entry = answer.calls[at], described = describeHistory(answer, { role, purpose }, 'chronicle');
    assert.deepEqual([entry.role, entry.purpose], [role, purpose]);
    const calls = entry.range.completed + at + 2;
    assert.deepEqual(tilesAs(described).filter((_, index) => index !== 1), [
      ['Calls', formatCount(calls), null, PURPOSE_NOTES[`${role}/${purpose}`]], ['Median', formatMillis(entry.range.total.p50), 'ms', 'per call, over the range'], ['95th percentile', formatMillis(entry.range.total.p95), 'ms', 'per call, over the range'],
      ['Failed', formatShare(at + 2, calls), '%', `${at + 2} of ${formatCount(calls)} calls`], ['Busiest minute', String(30 + at), 'calls', `Dec 5 0${at}:1${at} UTC${purpose === 'all' ? '' : ` · at most ${entry.range.inFlightMax} in flight`}`]
    ]);
    assert.deepEqual(chartOf(described, 'latency').series.map(series => series.values[40]), ['p99', 'p95', 'p50'].map(key => entry.total[key][40] / 1000));
    const size = role === 'embedding' ? entry.texts[40] : entry.inputTokens[40] + entry.outputTokens[40];
    assert.equal(chartOf(described, 'throughput').series[0].values[40], size / 300);
    assert.deepEqual(chartOf(described, 'failures').series.find(stack => stack.key === 'busy').values.slice(20, 26), [0, 1, 2, 3, 4, 5].map(index => (index === at ? at + 2 : 0)));
    seen.add(JSON.stringify([tilesAs(described), chartOf(described, 'latency').series, chartOf(described, 'throughput').series, chartOf(described, 'failures').series]));
  }
  assert.equal(seen.size, selections.length, 'no two selections show the same');
});
test('tokens in a tile at the edges of its two forms, and the rate of a last point that is partly recorded', () => {
  const sized = sum => { const shown = describeHistory(edited(ANNOTATION.history['24h'], value => { const entry = value.calls.find(item => item.role === 'annotation' && item.purpose === 'all'); entry.range.inputTokens = sum; entry.range.outputTokens = 0; }), OF_ANNOTATION, 'chronicle').tiles[1]; return `${shown.value}${shown.unit === null ? '' : ` ${shown.unit}`}`; };
  assert.deepEqual([999_999, 1_000_000, 999_949_999, 999_950_000].map(sized), ['999,999', '1.0 M', '999.9 M', '1,000.0 M']);
  // The newest point has two of its five minutes recorded: its tokens are over those 120 seconds.
  const partly = edited(ANNOTATION.history['24h'], value => { value.covered[287] = 2; });
  const all = entryOf(partly, 'annotation', 'all');
  assert.equal(chartOf(describeHistory(partly, OF_ANNOTATION, 'chronicle'), 'throughput').series[0].values[287], (all.inputTokens[287] + all.outputTokens[287]) / 120);
});
test('one of a thing is named as one: a call, and the index\'s unit', () => {
  const one = describeSummary(edited(HAYSTACK.summary, value => { value.index = { ...value.index, sources: 1, embedded: 1 }; }), null, 'haystack');
  assert.deepEqual([one.index.figures[0].text, one.index.figures[3].text, one.index.bar.label], [' record embedded with this model', 'of 1 record', '1 of 1 record embedded, 0 waiting, 0 failed']);
  const many = describeSummary(HAYSTACK.summary, null, 'haystack');
  assert.deepEqual([many.index.figures[0].text, many.index.figures[3].text], [' records embedded with this model', 'of 412 records']);
});
test('an annotation entry has its three token members; without one, or with a purpose that is not the role\'s, the answer is refused', async () => {
  const reasonOf = async edit => {
    const { fetch } = fakeFetch(reply(200, edited(ANNOTATION.history['24h'], edit)));
    const cause = await client(fetch).history('24h', never()).then(() => null, failure => failure);
    return cause === null ? null : cause.reason;
  };
  const annotationAt = value => value.calls.findIndex(item => item.role === 'annotation');
  assert.equal(await reasonOf(() => {}), null);
  assert.equal(await reasonOf(value => { delete value.calls[annotationAt(value)].usageCalls; }), 'calls[3].usageCalls');
  assert.equal(await reasonOf(value => { delete value.calls[annotationAt(value)].range.usageCalls; }), 'calls[3].range.usageCalls');
  assert.equal(await reasonOf(value => { delete value.calls[annotationAt(value)].outputTokens; }), 'calls[3].outputTokens');
  assert.equal(await reasonOf(value => { value.calls[annotationAt(value)].purpose = 'documents'; }), 'calls[3].purpose');
  assert.equal(await reasonOf(value => { value.calls[annotationAt(value)].purpose = 'rehearsal'; }), 'calls[3].purpose');
  assert.equal(await reasonOf(value => { value.calls[0].purpose = 'mcp-test'; }), 'calls[0].purpose');
});

test('a range without calls, one without failures, one in which nothing was recorded', () => {
  const held = describeHistory(HELD.history['1h'], ALL, 'haystack');
  assert.deepEqual(held.tiles.map(tile => [tile.value, tile.note]), [['0', 'documents and queries'], ['0', 'nothing was sent'], ['–', 'no calls'], ['–', 'no calls'], ['–', 'no calls'], ['–', 'no calls']]);
  assert.deepEqual(held.charts.map(chart => [chart.empty, chart.label]), [
    ['No calls in this range.', 'Latency: no calls in this range'], ['No calls in this range.', 'Throughput: no calls in this range'], ['No calls in this range.', 'Failures: no calls in this range'],
    [null, 'Records waiting to be embedded. The same figures are in the table Data below.']
  ]);
  assert.deepEqual(chartOf(held, 'backlog').series[0].values.slice(12, 16), [5, 5, 6, 6]);
  const quiet = describeHistory(HAYSTACK.history['1h'], { role: 'embedding', purpose: 'queries' }, 'haystack');
  assert.deepEqual([chartOf(quiet, 'failures').empty, chartOf(quiet, 'failures').label, chartOf(quiet, 'latency').empty], ['No failures in this range.', 'Failures: none in this range', null]);
  assert.deepEqual(chartOf(quiet, 'failures').legend.map(item => item.label), ['Timeout', 'Transport', 'HTTP error', 'Invalid output', 'Busy'], 'the five kinds, always');
  const blank = edited(HELD.history['1h'], value => { value.covered = value.covered.map(() => 0); for (const member of Object.keys(value.index)) value.index[member] = value.index[member].map(() => null); });
  const nothing = describeHistory(blank, ALL, 'haystack');
  assert.deepEqual(nothing.charts.map(chart => chart.empty), Array.from({ length: 4 }, () => 'Nothing was recorded in this range.'));
  assert.deepEqual(nothing.tiles.map(tile => [tile.value, tile.note]), [['–', 'documents and queries'], ['–', 'nothing recorded'], ['–', 'nothing recorded'], ['–', 'nothing recorded'], ['–', 'nothing recorded'], ['–', 'nothing recorded']]);
  const unread = describeHistory(edited(HELD.history['1h'], value => { value.index.pendingMax = value.index.pendingMax.map(() => null); }), ALL, 'haystack');
  assert.equal(chartOf(unread, 'backlog').empty, 'The index was not read in this range.');
  const refused = edited(HAYSTACK.history['1h'], value => { const [entry] = value.calls; entry.failed['model-identity'] = entry.completed; entry.range.failed['model-identity'] = entry.range.completed; for (const member of ['completed', 'texts']) { entry[member] = entry[member].map(() => 0); entry.range[member] = 0; } for (const key of ['p50', 'p95', 'p99']) { entry.total[key] = entry.total[key].map(() => null); entry.range.total[key] = null; } });
  const onlyRefused = describeHistory(refused, { role: 'embedding', purpose: 'queries' }, 'haystack');
  assert.deepEqual([chartOf(onlyRefused, 'latency').empty, chartOf(onlyRefused, 'throughput').empty, chartOf(onlyRefused, 'failures').empty], ['No completed calls in this range.', 'No completed calls in this range.', null]);
  assert.deepEqual(chartOf(onlyRefused, 'failures').legend.map(item => item.label), ['Timeout', 'Transport', 'HTTP error', 'Invalid output', 'Busy', 'Other'], '"Other" where it occurs');
  assert.deepEqual(onlyRefused.tiles.slice(1, 5).map(tile => [tile.value, tile.note]), [['–', 'no completed calls'], ['–', 'no completed calls'], ['–', 'no completed calls'], ['100.00', '194 of 194 calls']]);
});
test('the series: latency of `total` in milliseconds, texts by the recorded seconds, failures by kind, what waits at its highest', () => {
  const day = describeHistory(CHRONICLE.history['24h'], ALL, 'chronicle'), all = entryOf(CHRONICLE.history['24h'], 'embedding', 'all');
  assert.deepEqual(chartOf(day, 'latency').series.map(series => series.key), ['p99', 'p95', 'p50'], 'drawn 99th, 95th, median');
  assert.equal(chartOf(day, 'latency').series[2].values[0], all.total.p50[0] / 1000);
  assert.equal(chartOf(day, 'throughput').series[0].values[7], all.texts[7] / 300);
  const half = describeHistory(edited(CHRONICLE.history['24h'], value => { value.covered[287] = 2; }), ALL, 'chronicle');
  assert.equal(chartOf(half, 'throughput').series[0].values[287], all.texts[287] / 120, 'a partly recorded point is divided by what was recorded of it');
  const failures = chartOf(day, 'failures');
  assert.deepEqual(failures.series.map(stack => stack.key), ['timeout', 'transport', 'http', 'invalid', 'busy']);
  assert.equal(failures.series.find(stack => stack.key === 'invalid').values[201], 1);
  assert.equal(failures.unit, 'failed calls per 5 minutes');
  assert.deepEqual([chartOf(day, 'backlog').unit, chartOf(day, 'backlog').legend[0].label, chartOf(day, 'backlog').whole], ['pieces · not narrowed by Calls', 'Pieces waiting', true]);
  assert.deepEqual(chartOf(day, 'backlog').series[0].values, CHRONICLE.history['24h'].index.pendingMax);
  const folded = edited(CHRONICLE.history['24h'], value => { const entry = value.calls[2]; entry.failed['model-json'] = entry.completed.map((_, index) => (index === 5 ? 2 : 0)); entry.failed['model-response-bound'] = entry.completed.map((_, index) => (index === 5 ? 3 : 0)); entry.range.failed['model-json'] = 2; entry.range.failed['model-response-bound'] = 3; });
  assert.equal(chartOf(describeHistory(folded, ALL, 'chronicle'), 'failures').series.find(stack => stack.key === 'invalid').values[5], 5, 'three names are one kind');
  assert.deepEqual(chartOf(describeHistory(MANURE.history['7d'], ALL, 'manure'), 'failures').unit, 'failed calls per hour');
  assert.deepEqual(describeHistory(MANURE.history['7d'], ALL, 'manure').charts.map(chart => chart.marks.map(mark => mark.toFixed(4))), Array.from({ length: 4 }, () => ['0.5476']));
});
test('a gap is unrecorded points before the last recorded one; points after it are not yet recorded', () => {
  const gapped = edited(HAYSTACK.history['1h'], value => {
    for (const index of [10, 11, 12, 58, 59]) { value.covered[index] = 0; for (const member of Object.keys(value.index)) value.index[member][index] = null; const [entry] = value.calls; entry.completed[index] = null; entry.texts[index] = null; for (const key of ['p50', 'p95', 'p99']) entry.total[key][index] = null; }
  });
  const described = describeHistory(gapped, { role: 'embedding', purpose: 'queries' }, 'haystack'), latency = chartOf(described, 'latency');
  assert.deepEqual([latency.gaps, latency.gapNote], [[{ start: 10, end: 13 }], true]);
  assert.deepEqual(chartOf(described, 'throughput').series[0].values.slice(9, 14).map(value => value === null), [false, true, true, true, false]);
  const rows = latency.table.rows();
  assert.deepEqual([rows.length, latency.table.count, latency.table.columns], [60, '60 rows · newest first · times in UTC', ['Minute from', 'Calls', 'Median, ms', '95th, ms', '99th, ms']]);
  assert.deepEqual(rows.slice(0, 3).map(row => [row.time, row.note]), [['Dec 5 13:59', 'not yet recorded'], ['Dec 5 13:58', 'not yet recorded'], ['Dec 5 13:57', null]]);
  assert.deepEqual([rows[47].time, rows[47].note, rows[47].cells], ['Dec 5 13:12', 'not recorded', []]);
  assert.equal(chartOf(describeHistory(HAYSTACK.history['1h'], { role: 'embedding', purpose: 'queries' }, 'haystack'), 'latency').gapNote, false);
});
test('"Data": every point, newest first, the chart\'s numbers; a dash where a point had no call', () => {
  const week = describeHistory(MANURE.history['7d'], ALL, 'manure'), latency = chartOf(week, 'latency').table;
  assert.deepEqual([latency.name, latency.columns, latency.count], ['Latency, the data of the chart', ['Hour from', 'Calls', 'Median, ms', '95th, ms', '99th, ms'], '168 rows · newest first · times in UTC']);
  const rows = latency.rows(), all = entryOf(MANURE.history['7d'], 'embedding', 'all');
  assert.equal(rows.length, 168);
  assert.equal(rows[0].time, 'Dec 5 13:00');
  assert.deepEqual(rows[0].cells, [String(all.completed[167] + Object.values(all.failed).reduce((sum, values) => sum + values[167], 0)), ...['p50', 'p95', 'p99'].map(key => (all.total[key][167] === null ? '–' : String(Math.round(all.total[key][167] / 1000))))]);
  const idle = all.completed.findLastIndex((count, index) => count === 0 && Object.values(all.failed).every(values => values[index] === 0));
  assert.deepEqual(rows[167 - idle].cells, ['0', '–', '–', '–']);
  const throughput = chartOf(week, 'throughput').table, failures = chartOf(week, 'failures').table, backlog = chartOf(week, 'backlog').table;
  assert.deepEqual([throughput.columns, failures.columns, backlog.columns], [['Hour from', 'Calls', 'Texts', 'Texts per second'], ['Hour from', 'Calls', 'Failed', 'Timeout', 'Transport', 'HTTP error', 'Invalid output', 'Busy'], ['Hour from', 'Waiting']]);
  assert.deepEqual(failures.rows()[167 - 92].cells.slice(1), ['10', '3', '0', '0', '0', '7']);
  assert.deepEqual(backlog.rows()[167 - 92].cells, ['18,102']);
  assert.deepEqual(throughput.rows()[167 - 92].cells.slice(1), [formatCount(all.texts[92]), formatRate(all.texts[92] / 3600)]);
  const held = chartOf(describeHistory(HELD.history['1h'], ALL, 'haystack'), 'latency').table.rows();
  assert.deepEqual(held[0].cells, ['0', '–', '–', '–'], 'no entry: the rows are there and say no call');
});

// ---------------------------------------------------------------------------------------------
// Scales, labels, geometry

test('the value scale: three intervals, the smallest step that reaches the largest value; whole steps for counts', () => {
  // The largest value of every chart of the mockups (dev/mock/series.py) and the scale's top by the rule. Eleven are the
  // mockups' own tops; the five marked are lower than the mockups' written ones (45, 0.15, 15, 15, 12).
  const tops = [[948.3, false, 1200], [1180, false, 1200], [101.8, false, 120], [396.5, false, 450], [8.3138, false, 9], [34.9362, false, 36 /* 45 */], [0.1167, false, 0.12 /* 0.15 */], [3.1633, false, 3.6],
    [11, true, 12 /* 15 */], [12, true, 12 /* 15 */], [10, true, 12], [520, true, 600], [5803503, true, 6000000], [3, true, 3], [9, true, 9 /* 12 */], [18102, true, 21000]];
  for (const [largest, whole, top] of tops) assert.equal(niceScale(largest, whole).top, top, `the top for ${largest}`);
  assert.deepEqual(niceScale(948.3, false).ticks.map(tick => tick.label), ['0', '400', '800', '1,200']);
  assert.deepEqual(niceScale(0.1167, false).ticks.map(tick => tick.label), ['0', '0.04', '0.08', '0.12']);
  assert.deepEqual(niceScale(3.1633, false).ticks.map(tick => tick.label), ['0', '1.2', '2.4', '3.6']);
  assert.deepEqual(niceScale(5803503, true).ticks.map(tick => tick.label), ['0', '2 M', '4 M', '6 M']);
  assert.deepEqual(niceScale(4_400_000, true).ticks.map(tick => tick.label), ['0', '1.5 M', '3 M', '4.5 M']);
  assert.deepEqual(niceScale(18102, true).ticks.map(tick => tick.label), ['0', '7,000', '14,000', '21,000']);
  assert.deepEqual(niceScale(0, true).ticks.map(tick => tick.value), [0, 1, 2, 3], 'nothing to draw is a scale all the same');
  assert.deepEqual(niceScale(0, false).ticks.map(tick => tick.value), [0, 1, 2, 3]);
  assert.equal(niceScale(1200, false).top, 1200, 'a value on a top keeps it');
  assert.equal(niceScale(1200.01, false).top, 1500);
  assert.deepEqual(niceScale(2, true).ticks.map(tick => tick.value), [0, 1, 2, 3], 'a count has no step below one');
  assert.deepEqual(niceScale(4, true).ticks.map(tick => tick.value), [0, 2, 4, 6], 'nor a step of 1.5');
  assert.throws(() => niceScale(-1, false), /No largest value/);
});
test('time labels stand at round times of the UTC clock', () => {
  const labels = (from, until, range) => timeLabels(at(from), at(until), range).map(label => [label.text, Number(label.fraction.toFixed(4))]);
  // The mockups' three ranges give the mockups' labels.
  assert.deepEqual(labels('2026-12-05T13:00:00Z', '2026-12-05T14:00:00Z', '1h'), [['13:00', 0], ['13:15', 0.25], ['13:30', 0.5], ['13:45', 0.75], ['14:00', 1]]);
  assert.deepEqual(labels('2026-12-04T14:00:00Z', '2026-12-05T14:00:00Z', '24h').map(label => label[0]), ['14:00', '18:00', '22:00', '02:00', '06:00', '10:00', '14:00']);
  assert.deepEqual(labels('2026-11-28T14:00:00Z', '2026-12-05T14:00:00Z', '7d'), [['Nov 29', 0.0595], ['Nov 30', 0.2024], ['Dec 1', 0.3452], ['Dec 2', 0.4881], ['Dec 3', 0.631], ['Dec 4', 0.7738], ['Dec 5', 0.9167]]);
  // A range that ends at any minute, as an answer's does: the labels stay round and stand where their times are.
  assert.deepEqual(labels('2026-12-05T13:03:00Z', '2026-12-05T14:03:00Z', '1h'), [['13:15', 0.2], ['13:30', 0.45], ['13:45', 0.7], ['14:00', 0.95]]);
  assert.deepEqual(labels('2026-12-04T14:05:00Z', '2026-12-05T14:05:00Z', '24h').map(label => label[0]), ['18:00', '22:00', '02:00', '06:00', '10:00', '14:00']);
  assert.deepEqual(labels('2026-11-05T16:00:00Z', '2026-12-05T16:00:00Z', '30d').map(label => label[0]), ['Nov 10', 'Nov 15', 'Nov 20', 'Nov 25', 'Nov 30', 'Dec 5']);
  assert.throws(() => timeLabels(at('2026-12-05T14:00:00Z'), at('2026-12-05T13:00:00Z'), '1h'), /ends after it starts/);
});
// A chart of four points as describeHistory gives one, for the geometry's own cases.
const WIDTH = 534;
const chart = (kind, series, extra) => ({ id: 'test', kind, whole: false, empty: null, series, points: series.length === 0 ? 0 : series[0].values.length, labels: [{ fraction: 0, text: 'start' }, { fraction: 1, text: 'end' }], marks: [], gaps: [], ...extra });
test('the frame: one unit a pixel, the plot\'s edges, the grid at thirds, the labels\' anchors', () => {
  const layout = layoutChart(chart('area', [{ key: 'main', values: [0, 300, 600, 900] }], {}), WIDTH);
  assert.equal(layout.viewBox, '0 0 534 200');
  assert.deepEqual(layout.grid.map(line => [line.base, line.d, line.labelX, line.y, line.label]), [[true, 'M48 176.5H528', '42', '176.5', '0'], [false, 'M48 124.5H528', '42', '124.5', '300'], [false, 'M48 72.5H528', '42', '72.5', '600'], [false, 'M48 20.5H528', '42', '20.5', '900']]);
  assert.deepEqual(layout.ticks.map(tick => [tick.d, tick.x, tick.y, tick.anchor, tick.text]), [['M48.5 176V180', '48', '193', 'start', 'start'], ['M528.5 176V180', '528', '193', 'end', 'end']]);
  // Points stand in the middle of their slots; the area closes on the base line.
  assert.deepEqual(layout.areas, [{ key: 'main', area: 'M108 176L108 176L228 124L348 72L468 20L468 176Z', line: 'M108 176L228 124L348 72L468 20', markers: [] }]);
  const fraction = layoutChart(chart('area', [{ key: 'main', values: [1, 2, 3, 4] }], {}), 533.6);
  assert.equal(fraction.viewBox, '0 0 533.6 200', 'a measured width keeps its fraction');
  assert.throws(() => layoutChart(chart('area', [{ key: 'main', values: [1] }], {}), CHART_MIN_WIDTH - 1), /needs at least/);
});
test('lines break where a point has no value; a lone point is its marker; markers where a point is 8 px wide', () => {
  const values = [10, null, 30, 30], series = [{ key: 'p99', values: [40, null, 60, 90] }, { key: 'p95', values: [20, null, null, 45] }, { key: 'p50', values }];
  const wide = layoutChart(chart('lines', series, {}), WIDTH);
  assert.equal(wide.markers, true, '120 px a point');
  assert.deepEqual(wide.lines.map(line => [line.key, line.d]), [['p99', 'M108 106.7M348 72L468 20'], ['p95', 'M108 141.3M468 98'], ['p50', 'M108 158.7M348 124L468 124']]);
  assert.deepEqual(wide.lines[2].markers, [{ key: 'p50', shape: 'circle', cx: '108', cy: '158.7', r: '2.6' }, { key: 'p50', shape: 'circle', cx: '348', cy: '124', r: '2.6' }, { key: 'p50', shape: 'circle', cx: '468', cy: '124', r: '2.6' }]);
  assert.deepEqual(wide.lines[1].markers[1], { key: 'p95', shape: 'path', d: 'M468 94.6L471.2 100.4H464.8Z' });
  assert.deepEqual(wide.lines[0].markers[2], { key: 'p99', shape: 'rect', x: '465.4', y: '17.4', size: '5.2' });
  // 288 points in 480 px: no markers, but a point without a neighbour is drawn as one.
  const many = Array.from({ length: 288 }, (_, index) => (index === 5 || index >= 200 ? 50 : null));
  const narrow = layoutChart(chart('lines', [{ key: 'p50', values: many }], {}), WIDTH);
  assert.equal(narrow.markers, false);
  assert.deepEqual(narrow.lines[0].markers.length, 1);
  assert.equal(narrow.lines[0].markers[0].cx, '57.2');
  assert.equal(layoutChart(chart('lines', [{ key: 'p50', values: Array.from({ length: 60 }, () => 1) }], {}), WIDTH).markers, true, '60 points at 1440 px: 8 px each');
  assert.equal(layoutChart(chart('lines', [{ key: 'p50', values: Array.from({ length: 60 }, () => 1) }], {}), 500).markers, false);
});
test('an area: a point between two gaps, which has neither a width to fill nor a neighbour to be joined with, is drawn as a marker', () => {
  const layout = layoutChart(chart('area', [{ key: 'main', values: [null, 3, null, 1.5, 3] }], { gaps: [{ start: 0, end: 1 }, { start: 2, end: 3 }] }), WIDTH);
  assert.deepEqual(layout.areas, [{ key: 'main', area: 'M192 176L192 20L192 176ZM384 176L384 98L480 20L480 176Z', line: 'M192 20M384 98L480 20', markers: [{ key: 'main', shape: 'circle', cx: '192', cy: '20', r: '2.6' }] }]);
  // A run of two or more points is an area and its line: no marker, however wide a point is.
  assert.deepEqual(layoutChart(chart('area', [{ key: 'main', values: [1, 2, 3, 4] }], {}), WIDTH).areas[0].markers, []);
  assert.deepEqual(layoutChart(chart('area', [{ key: 'main', values: Array.from({ length: 288 }, (_, index) => (index === 100 ? 5 : null)) }], {}), WIDTH).areas[0].markers.length, 1, 'also where a point is under two pixels wide');
});
test('bars: stacked in the legend\'s order from the base line; a gap of a pixel where a point is 4 px wide', () => {
  const stacks = [{ key: 'timeout', values: [2, 0, 0, 1] }, { key: 'busy', values: [1, 0, 3, 0] }];
  const layout = layoutChart(chart('bars', stacks, { whole: true }), WIDTH);
  assert.deepEqual(layout.grid.map(line => line.label), ['0', '1', '2', '3']);
  assert.deepEqual(layout.bars, [
    { key: 'timeout', x: '48.5', y: '72', width: '119', height: '104' }, { key: 'busy', x: '48.5', y: '20', width: '119', height: '52' },
    { key: 'busy', x: '288.5', y: '20', width: '119', height: '156' }, { key: 'timeout', x: '408.5', y: '124', width: '119', height: '52' }
  ]);
  const thin = layoutChart(chart('bars', [{ key: 'timeout', values: Array.from({ length: 288 }, (_, index) => (index === 1 ? 4 : 0)) }], { whole: true }), WIDTH);
  assert.deepEqual(thin.bars, [{ key: 'timeout', x: '49.7', y: '72', width: '1.7', height: '104' }], 'below 4 px a point: no gap, no half pixel');
});
test('marks, gaps and an empty chart', () => {
  const series = [{ key: 'main', values: [1, 2, 3, 4] }];
  const marked = layoutChart(chart('area', series, { marks: [1 / 3, 0.9, 0.91] }), WIDTH);
  assert.deepEqual(marked.marks.map(mark => mark.d), ['M208.5 3V176', 'M480.5 3V176', 'M485.5 3V176']);
  assert.deepEqual(marked.marks.map(mark => mark.label), [{ x: '213.5', y: '13', end: false, text: 'model changed' }, { x: '475.5', y: '13', end: true, text: 'model changed' }, null], 'right of the line; left of it in the last quarter; none over another');
  const gapped = layoutChart(chart('area', [{ key: 'main', values: [1.5, null, null, 4.5] }], { gaps: [{ start: 1, end: 3 }] }), WIDTH);
  assert.deepEqual(gapped.gaps, [{ x: '168', y: '20', width: '240', height: '156' }]);
  assert.equal(gapped.areas[0].line, 'M108 124M468 20');
  const empty = layoutChart(chart('lines', [], { points: 60, empty: 'No calls in this range.', marks: [0.5] }), WIDTH);
  assert.deepEqual([empty.empty, empty.marks, empty.lines, empty.markers], [{ x: '288', y: '98', text: 'No calls in this range.' }, [], [], true]);
  assert.deepEqual(empty.grid.map(line => line.label), ['0', '', '', ''], 'the grid stays; only 0 is named');
  assert.equal(empty.ticks.length, 2);
});
test('time labels closer than 64 px are thinned, counted from the newest', () => {
  const labels = Array.from({ length: 7 }, (_, index) => ({ fraction: index / 6, text: String(index) }));
  const series = [{ key: 'main', values: [1, 2] }];
  assert.deepEqual(layoutChart(chart('area', series, { labels }), WIDTH).ticks.map(tick => tick.text), ['0', '1', '2', '3', '4', '5', '6'], '80 px apart at 1440 px');
  assert.deepEqual(layoutChart(chart('area', series, { labels }), 330).ticks.map(tick => tick.text), ['0', '2', '4', '6'], '46 px apart: every second');
});

// ---------------------------------------------------------------------------------------------
// Numbers and times

test('numbers: thousands, milliseconds below and above ten, rates, shares', () => {
  assert.deepEqual([formatCount(0), formatCount(999), formatCount(5812443)], ['0', '999', '5,812,443']);
  assert.deepEqual([formatMillis(38_370), formatMillis(1_180_000), formatMillis(10_000), formatMillis(9_960), formatMillis(9_940), formatMillis(2_540), formatMillis(400)], ['38', '1,180', '10', '10', '9.9', '2.5', '0.4']);
  assert.deepEqual([formatRate(0), formatRate(0.11666), formatRate(8.3138), formatRate(34.94), formatRate(2479.5)], ['0', '0.117', '8.31', '34.9', '2,480']);
  assert.deepEqual([formatShare(0, 194), formatShare(78, 37511), formatShare(194, 194)], ['0', '0.21', '100.00']);
  assert.throws(() => formatShare(1, 0), /No share/);
  assert.throws(() => formatCount(Number.NaN), /No count/);
});
test('times are UTC, whatever the zone of the process', () => {
  const zone = process.env.TZ;
  try {
    // An instant near midnight UTC is another day east and west of it.
    for (const TZ of ['Pacific/Kiritimati', 'America/Los_Angeles', 'UTC']) {
      process.env.TZ = TZ;
      assert.equal(formatUtc(at('2026-12-05T23:58:00Z')), '2026-12-05 23:58 UTC', TZ);
      assert.equal(formatDay(at('2026-12-06T00:02:00Z')), 'Dec 6 00:02', TZ);
      assert.equal(formatSpan(at('2026-12-04T23:00:00Z'), at('2026-12-05T00:00:00Z')), 'From 2026-12-04 23:00 to 2026-12-05 00:00 UTC.', TZ);
      assert.deepEqual(timeLabels(at('2026-11-28T14:00:00Z'), at('2026-12-05T14:00:00Z'), '7d').map(label => label.text), ['Nov 29', 'Nov 30', 'Dec 1', 'Dec 2', 'Dec 3', 'Dec 4', 'Dec 5'], TZ);
    }
  } finally { if (zone === undefined) delete process.env.TZ; else process.env.TZ = zone; }
});
test('ages: seconds, minutes, hours with their minutes, days to the nearest', () => {
  const SECOND = 1000, MINUTE = 60 * SECOND, HOUR = 60 * MINUTE, DAY = 24 * HOUR;
  assert.deepEqual([formatAge(0), formatAge(12 * SECOND), formatAge(59_999), formatAge(MINUTE), formatAge(59 * MINUTE + 59 * SECOND)], ['0 s', '12 s', '59 s', '1 min', '59 min']);
  assert.deepEqual([formatAge(16 * HOUR), formatAge(2 * HOUR + 12 * MINUTE), formatAge(DAY - 1)], ['16 h', '2 h 12 min', '23 h 59 min']);
  assert.deepEqual([formatAge(DAY), formatAge(17 * DAY + 4 * HOUR), formatAge(37 * DAY + 22 * HOUR)], ['1 d', '17 d', '38 d']);
  assert.equal(formatAge(-5 * SECOND), '0 s', 'a time ahead of the answer\'s');
});

// ---------------------------------------------------------------------------------------------
// The refresh

// A clock and timers a case moves by hand.
function controlled() {
  let now = 0, next = 1;
  const timers = new Map();
  return {
    now: () => now,
    setTimeout(run, delay) { const id = next++; timers.set(id, { at: now + delay, run }); return id; },
    clearTimeout(id) { timers.delete(id); },
    pending: () => timers.size,
    // Moves the clock: what was already settling settles at the present time first, then each timer runs at its own.
    async advance(ms) {
      await settle();
      const until = now + ms;
      for (;;) {
        const due = [...timers.entries()].filter(([, timer]) => timer.at <= until).sort((a, b) => a[1].at - b[1].at)[0];
        if (due === undefined) break;
        timers.delete(due[0]); now = due[1].at; due[1].run();
        await settle();
      }
      now = until;
      await settle();
    }
  };
}
const settle = async () => { for (let turn = 0; turn < 10; turn++) await Promise.resolve(); };
const INTERVAL = 30_000;
// `gate.ready` is what the reader answers when the refresh asks whether a read may be made now.
function refresherOf(clock, behaviour) {
  const reads = [], faults = [], gate = { ready: true };
  const read = signal => { const entry = { at: clock.now(), signal, release: null }; reads.push(entry); return behaviour(entry); };
  const refresher = createRefresher({ read, ready: () => gate.ready, intervalMs: () => INTERVAL, now: clock.now, setTimeout: clock.setTimeout, clearTimeout: clock.clearTimeout, fault: cause => faults.push(cause) });
  return { refresher, reads, faults, gate };
}
test('the production intervals', () => {
  assert.equal(SUMMARY_REFRESH_MS, 30_000);
  assert.deepEqual(HISTORY_REFRESH_MS, { '1h': 60_000, '24h': 300_000, '7d': 3_600_000, '30d': 3_600_000 });
});
test('a refresh reads at once, then one interval after each read settled, and not before', async () => {
  const clock = controlled(), { refresher, reads } = refresherOf(clock, async () => true);
  refresher.start();
  await settle();
  assert.equal(reads.length, 1);
  await clock.advance(INTERVAL - 1);
  assert.equal(reads.length, 1, 'nothing before the interval');
  await clock.advance(1);
  assert.equal(reads.length, 2, 'one read at it');
  await clock.advance(10 * INTERVAL);
  assert.equal(reads.length, 12);
  assert.deepEqual(reads.map(read => read.at), Array.from({ length: 12 }, (_, index) => index * INTERVAL));
});
test('a slow read is never overlapped: the next is timed from its settling', async () => {
  const clock = controlled(), { refresher, reads } = refresherOf(clock, entry => new Promise(resolve => { entry.release = () => resolve(true); }));
  refresher.start();
  await clock.advance(5 * INTERVAL);
  assert.equal(reads.length, 1, 'no second read while the first is in flight');
  reads[0].release();
  await clock.advance(INTERVAL - 1);
  assert.equal(reads.length, 1, 'nothing before one interval after it settled');
  await clock.advance(1);
  assert.deepEqual(reads.map(read => read.at), [0, 6 * INTERVAL]);
});
test('paused, nothing is read; a read in flight is aborted and counts as not made', async () => {
  const clock = controlled(), { refresher, reads } = refresherOf(clock, entry => new Promise(resolve => { entry.release = () => resolve(true); }));
  refresher.start();
  await settle();
  refresher.pause();
  assert.equal(reads[0].signal.aborted, true);
  reads[0].release();
  await clock.advance(10 * INTERVAL);
  assert.deepEqual([reads.length, clock.pending()], [1, 0], 'no timer is left');
  refresher.start();
  await settle();
  assert.equal(reads.length, 2, 'the aborted read was none: resumed, it reads at once');
});
test('resumed before the interval has passed it waits for the rest; after it, it reads at once', async () => {
  const clock = controlled(), { refresher, reads } = refresherOf(clock, async () => true);
  refresher.start();
  await clock.advance(10_000);
  refresher.pause();
  await clock.advance(5_000);
  refresher.start();
  await clock.advance(INTERVAL - 15_000 - 1);
  assert.equal(reads.length, 1);
  await clock.advance(1);
  assert.equal(reads.length, 2, 'at the interval after the last read, not after the resumption');
  refresher.pause();
  await clock.advance(3 * INTERVAL);
  refresher.start();
  await settle();
  assert.deepEqual(reads.map(read => read.at), [0, INTERVAL, 4 * INTERVAL]);
});
test('a read is made only by a reader that is ready when it is due: asked at the timer, at a start and at a restart; the next look is an interval later', async () => {
  const clock = controlled(), { refresher, reads, gate } = refresherOf(clock, async () => true);
  refresher.start();
  await clock.advance(INTERVAL);
  assert.equal(reads.length, 2);
  // Not ready just before the timer is due (what would have paused the refresh has not run yet).
  gate.ready = false;
  await clock.advance(3 * INTERVAL);
  assert.deepEqual([reads.length, clock.pending()], [2, 1], 'no read; one timer looks again');
  gate.ready = true;
  await clock.advance(INTERVAL);
  assert.deepEqual(reads.map(read => read.at), [0, INTERVAL, 5 * INTERVAL], 'ready again: the read of the next look');
  // A resumption and a restart ask as well.
  refresher.pause();
  gate.ready = false;
  await clock.advance(2 * INTERVAL);
  refresher.start();
  refresher.restart();
  await settle();
  assert.equal(reads.length, 3);
  gate.ready = true;
  await clock.advance(INTERVAL);
  assert.equal(reads.length, 4);
});
test('a read that ends the refresh is the last until a restart; a restart reads at once and aborts what was in flight', async () => {
  const clock = controlled();
  let more = false;
  const { refresher, reads } = refresherOf(clock, async () => more);
  refresher.start();
  await clock.advance(10 * INTERVAL);
  assert.equal(reads.length, 1, 'no session, or another version: asked once');
  more = true;
  refresher.restart();
  await settle();
  assert.equal(reads.length, 2);
  await clock.advance(INTERVAL);
  assert.equal(reads.length, 3);
  const slow = refresherOf(clock, entry => new Promise(resolve => { entry.release = () => resolve(true); }));
  slow.refresher.start();
  await settle();
  slow.refresher.restart();
  await settle();
  assert.deepEqual([slow.reads.length, slow.reads[0].signal.aborted, slow.reads[1].signal.aborted], [2, true, false]);
});
test('a read that rejects ends the refresh and is reported, not swallowed', async () => {
  const clock = controlled(), broken = new Error('a defect of the view');
  const { refresher, reads, faults } = refresherOf(clock, async () => { throw broken; });
  refresher.start();
  await clock.advance(10 * INTERVAL);
  assert.deepEqual([reads.length, faults], [1, [broken]]);
});

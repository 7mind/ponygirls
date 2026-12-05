// The mockups' pages as answers of /api/models/v1: what `export.mjs` writes as <page>.json. Each page is its
// summary and the histories its view asks for, in the shape of version 1 (shared/model-http/README.md), built from
// the series of the mockups' generator (series.py) and from the facts its pages state. Synthetic, as the mockups are.
import { createHash } from 'node:crypto';

const MICROS_PER_MILLI = 1000;
const KIND_NAMES = { timeout: 'model-timeout', transport: 'model-transport', http: 'model-http', invalid: 'model-output', busy: 'model-busy' };
// The pages draw a role's calls together. An answer has the two purposes beside their sum: a fixed share of every
// count is the queries', the rest the documents'; a purpose's times are the sum's.
const QUERY_SHARE = 0.04;
// The page of the annotation model draws that role's calls together; of every count a fixed share is the MCP test's.
const MCP_TEST_SHARE = 0.06;
const WAIT_MICROS = { p50: 600, p95: 2400, p99: 2500 };
const TOKENS_PER_TEXT = 38, BYTES_PER_TEXT = 610;

const hex = (seed, length) => createHash('sha256').update(seed).digest('hex').slice(0, length);
// A manifest id that reads as the pages show it: its first eight and its last four characters.
const manifestId = (head, tail) => `${head}${hex(`manifest ${head}`, 52)}${tail}`;
const COMMIT_914 = '914f7f89a1b2c3d4e5f60718293a4b5c6d7e8f90', COMMIT_5C0 = `5c0e21ab${hex('commit 5c0e21ab', 32)}`;
const WEIGHTS_914 = `914f7f89${hex('weights 914f7f89', 56)}`, WEIGHTS_5C0 = `5c0e21ab${hex('weights 5c0e21ab', 56)}`;
const MODEL = 'google/embeddinggemma-2';
const QUERY_PREFIX = 'task: search result | query: ', DOCUMENT_PREFIX = 'title: none | text: ';
const details = (runtime, weights) => ({ name: 'EmbeddingGemma 2', weights, runtime, dtype: 'bfloat16', pooling: 'mean', maxInputTokens: 8192, nativeDimensions: 768, matryoshka: [512, 256, 128] });
const manifest = (id, revision, dimensions, detail) => ({ id, model: MODEL, revision, dimensions, normalization: 'cosine', queryPrefix: QUERY_PREFIX, documentPrefix: DOCUMENT_PREFIX, details: detail });
const revision = (commit, runtime) => `${commit}:vllm-${runtime}:bf16:text-only:8192:mean`;
export const MANIFESTS = {
  v33at256: manifest(manifestId('7ccc2058', '0012'), revision(COMMIT_914, '0.33.0'), 256, details('vLLM 0.33.0', WEIGHTS_914)),
  v33at768: manifest(manifestId('0d3646de', '04c8'), revision(COMMIT_914, '0.33.0'), 768, details('vLLM 0.33.0', WEIGHTS_914)),
  v32at768: manifest(manifestId('dd7f554c', '26be'), revision(COMMIT_914, '0.32.0'), 768, details('vLLM 0.32.0', WEIGHTS_914)),
  v31at768: manifest(manifestId('a41c09e7', '77d3'), revision(COMMIT_5C0, '0.31.2'), 768, details('vLLM 0.31.2', WEIGHTS_5C0))
};
const declared = value => ({ ...value, details: null });
const ANNOTATION = { model: 'deepseek-ai/DeepSeek-V4.1-Flash-1017', revision: '2026-10-17', policy: 'strict-json-schema:responseTokens32768' };
const AT = '2026-12-05T14:00:00Z', INDEX_MINUTE = '2026-12-05T13:59:00Z';
const before = (iso, seconds) => new Date(Date.parse(iso) - seconds * 1000).toISOString().replace('.000Z', 'Z');

const total = values => values.reduce((sum, value) => sum + value, 0);
// Whole numbers that add up to `sum`, each within one of its exact value (largest remainders first).
function wholes(exact, sum) {
  const floors = exact.map(Math.floor);
  const order = exact.map((value, index) => [value - floors[index], index]).sort((a, b) => b[0] - a[0] || a[1] - b[1]);
  for (let left = sum - total(floors), at = 0; left > 0; left--, at++) floors[order[at][1]]++;
  if (total(floors) !== sum) throw new Error(`The whole numbers do not add up to ${sum}`);
  return floors;
}
const micros = millis => (millis === null ? null : Math.round(millis * MICROS_PER_MILLI));

// One entry of `calls` from per-point counts and times.
function entry(role, purpose, counts, times, rangeTimes, busiest, inFlightMax) {
  const { completed, failed, texts } = counts, points = completed.length;
  const zeros = Array.from({ length: points }, () => 0);
  const histogram = pick => ({ count: completed, ...Object.fromEntries(['p50', 'p95', 'p99'].map(key => [key, completed.map((count, index) => (count === 0 || times[key][index] === null ? null : pick(key, times[key][index])))])) });
  const rangeHistogram = pick => ({ count: total(completed), ...Object.fromEntries(['p50', 'p95', 'p99'].map(key => [key, total(completed) === 0 ? null : pick(key, rangeTimes[key])])) });
  const waited = key => WAIT_MICROS[key], asked = (key, value) => Math.max(0, value - WAIT_MICROS[key]), whole = (_, value) => value;
  const pair = purpose !== 'all';
  return {
    role, purpose, completed, cancelled: zeros,
    failed: Object.fromEntries(Object.entries(failed).filter(([, values]) => total(values) > 0)),
    texts, bytes: texts.map(value => value * BYTES_PER_TEXT), inputTokens: texts.map(value => value * TOKENS_PER_TEXT), usageCalls: completed,
    ...(pair ? { inFlightMax: completed.map(count => (count === 0 ? 0 : Math.min(inFlightMax, count))) } : {}),
    wait: histogram(waited), request: histogram(asked), total: histogram(whole),
    range: {
      completed: total(completed), cancelled: 0,
      failed: Object.fromEntries(Object.entries(failed).map(([name, values]) => [name, total(values)]).filter(([, value]) => value > 0)),
      texts: total(texts), bytes: total(texts) * BYTES_PER_TEXT, inputTokens: total(texts) * TOKENS_PER_TEXT, usageCalls: total(completed),
      ...(pair ? { inFlightMax } : {}),
      wait: rangeHistogram(waited), request: rangeHistogram(asked), total: rangeHistogram(whole), busiest
    }
  };
}
// One entry of `calls` of the annotation role: tokens where an embedding entry has texts and bytes. Every completed
// call reported its tokens (`usageCalls`).
function annotationEntry(purpose, counts, times, rangeTimes, busiest, inFlightMax) {
  const { completed, failed, tokensIn, tokensOut } = counts, points = completed.length;
  const zeros = Array.from({ length: points }, () => 0);
  const histogram = pick => ({ count: completed, ...Object.fromEntries(['p50', 'p95', 'p99'].map(key => [key, completed.map((count, index) => (count === 0 || times[key][index] === null ? null : pick(key, times[key][index])))])) });
  const rangeHistogram = pick => ({ count: total(completed), ...Object.fromEntries(['p50', 'p95', 'p99'].map(key => [key, total(completed) === 0 ? null : pick(key, rangeTimes[key])])) });
  const waited = key => WAIT_MICROS[key], asked = (key, value) => Math.max(0, value - WAIT_MICROS[key]), whole = (_, value) => value;
  const pair = purpose !== 'all';
  return {
    role: 'annotation', purpose, completed, cancelled: zeros,
    failed: Object.fromEntries(Object.entries(failed).filter(([, values]) => total(values) > 0)),
    inputTokens: tokensIn, outputTokens: tokensOut, usageCalls: completed,
    ...(pair ? { inFlightMax: completed.map(count => (count === 0 ? 0 : Math.min(inFlightMax, count))) } : {}),
    wait: histogram(waited), request: histogram(asked), total: histogram(whole),
    range: {
      completed: total(completed), cancelled: 0,
      failed: Object.fromEntries(Object.entries(failed).map(([name, values]) => [name, total(values)]).filter(([, value]) => value > 0)),
      inputTokens: total(tokensIn), outputTokens: total(tokensOut), usageCalls: total(completed),
      ...(pair ? { inFlightMax } : {}),
      wait: rangeHistogram(waited), request: rangeHistogram(asked), total: rangeHistogram(whole), busiest
    }
  };
}
// The annotation role's three entries from the page's series: the two purposes and their sum.
function annotationEntries(page, busiest, inFlight) {
  const { series, facts } = page;
  const failed = Object.fromEntries(Object.entries(series.fail).map(([kind, values]) => [KIND_NAMES[kind], values]));
  const completed = series.calls.map((calls, index) => calls - total(Object.values(failed).map(values => values[index])));
  if (completed.some(value => value < 0)) throw new Error('A point has more failed calls than calls');
  const times = Object.fromEntries(['p50', 'p95', 'p99'].map(key => [key, series[key].map(micros)]));
  const weighted = key => Math.round(total(series[key].map((value, index) => value * series.calls[index])) / Math.max(1, total(series.calls)));
  const rangeTimes = { p50: micros(facts.median), p95: micros(facts.high), p99: micros(weighted('p99')) };
  const part = values => values.map(value => Math.round(value * MCP_TEST_SHARE));
  const all = { completed, failed, tokensIn: series.tokensIn, tokensOut: series.tokensOut };
  const test = { completed: part(completed), failed: Object.fromEntries(Object.entries(failed).map(([name, values]) => [name, part(values)])), tokensIn: part(series.tokensIn), tokensOut: part(series.tokensOut) };
  const main = { completed: rest(completed, test.completed), failed: Object.fromEntries(Object.entries(failed).map(([name, values]) => [name, rest(values, test.failed[name])])), tokensIn: rest(series.tokensIn, test.tokensIn), tokensOut: rest(series.tokensOut, test.tokensOut) };
  const share = fraction => ({ ...busiest, calls: Math.max(1, Math.round(busiest.calls * fraction)) });
  return [
    annotationEntry('annotation', main, times, rangeTimes, share(1 - MCP_TEST_SHARE), inFlight.annotation),
    annotationEntry('mcp-test', test, times, rangeTimes, share(MCP_TEST_SHARE), inFlight.mcpTest),
    annotationEntry('all', all, times, rangeTimes, busiest, null)
  ];
}
// The counts and times of a page's series: the sum of the role.
function summed(page) {
  const { series, facts } = page, points = series.calls.length;
  const failed = Object.fromEntries(Object.entries(series.fail).map(([kind, values]) => [KIND_NAMES[kind], values]));
  const failedAt = index => total(Object.values(failed).map(values => values[index]));
  const completed = series.calls.map((calls, index) => calls - failedAt(index));
  if (completed.some(value => value < 0)) throw new Error('A point has more failed calls than calls');
  const texts = wholes(series.thr.map(rate => rate * facts.stepSeconds), facts.texts);
  const times = Object.fromEntries(['p50', 'p95', 'p99'].map(key => [key, series[key].map(micros)]));
  const weighted = key => Math.round(total(series[key].map((value, index) => (value === null ? 0 : value * series.calls[index]))) / Math.max(1, total(series.calls)));
  return { points, counts: { completed, failed, texts }, times, rangeTimes: { p50: micros(facts.median), p95: micros(facts.high), p99: micros(weighted('p99')) } };
}
const share = values => values.map(value => Math.round(value * QUERY_SHARE));
const rest = (values, part) => values.map((value, index) => value - part[index]);
function pairs(page, busiest, inFlight) {
  const all = summed(page), queries = { completed: share(all.counts.completed), failed: Object.fromEntries(Object.entries(all.counts.failed).map(([name, values]) => [name, share(values)])), texts: share(all.counts.texts) };
  const documents = { completed: rest(all.counts.completed, queries.completed), failed: Object.fromEntries(Object.entries(all.counts.failed).map(([name, values]) => [name, rest(values, queries.failed[name])])), texts: rest(all.counts.texts, queries.texts) };
  const part = (calls, fraction) => (calls === null ? null : { ...calls, calls: Math.max(1, Math.round(calls.calls * fraction)) });
  return [
    entry('embedding', 'documents', documents, all.times, all.rangeTimes, part(busiest, 1 - QUERY_SHARE), inFlight.documents),
    entry('embedding', 'queries', queries, all.times, all.rangeTimes, part(busiest, QUERY_SHARE), inFlight.queries),
    entry('embedding', 'all', all.counts, all.times, all.rangeTimes, busiest, null)
  ];
}
function history(range, page, calls, index, marks) {
  const { facts } = page, points = page.series.calls.length, from = Date.parse(facts.start);
  return {
    version: 1, range, from: facts.start, until: new Date(from + points * facts.stepSeconds * 1000).toISOString().replace('.000Z', 'Z'), stepSeconds: facts.stepSeconds,
    covered: Array.from({ length: points }, () => facts.stepSeconds / 60), calls, index, marks
  };
}
// The index a point: what waits is the page's series; the rest follows from the sources.
function indexSeries(waiting, sources, failed) {
  const pendingMax = waiting.map(Math.round), source = index => (typeof sources === 'function' ? sources(index) : sources);
  return {
    sources: pendingMax.map((_, index) => source(index)), embedded: pendingMax.map((value, index) => source(index) - value - failed), pending: pendingMax, pendingMax,
    failed: pendingMax.map(() => failed)
  };
}
const summary = (embedding, index, annotation) => ({ version: 1, at: AT, embedding, ...(annotation === null ? {} : { annotation }), index });
const adopted = (value, source, at) => ({ id: value.id, source, at });
const earlier = (value, source, from, until, embedded) => ({ manifest: value, source, from, until, embedded, at: before(until, 60) });

/**
 * The seven pages: `name` (the mockups' file without its ending), the dashboard, the selection its view is drawn with
 * and the answers. `pages` is what series.py printed.
 */
export function mockAnswers({ pages }) {
  const chronicle = pages['chronicle-models'], change = pages['chronicle-models-change'], haystack = pages['haystack-models'], held = pages['haystack-models-held'], manure = pages['manure-models'];
  const annotation = pages['chronicle-models-annotation'];
  const SOURCES = 5_812_443, CHANGE_AT = '2026-12-04T22:00:00Z', RATE_PER_MINUTE = 1880, EMBEDDED_AGAIN = 1_801_857;
  const minuteBusiest = facts => ({ calls: facts.busiestCalls, from: facts.busiestFrom, seconds: 60 });
  const older = earlier(MANIFESTS.v32at768, 'reported', '2026-10-02T08:15:00Z', '2026-11-18T09:42:00Z', 5_204_118);
  // The hour's history of the page of a change: what the rate is read from. The page draws 24 hours; of this hour only the
  // index's growth is on it ("1,880 passages per minute over the last hour"), so no calls are made up for it.
  const lastHour = Array.from({ length: 60 }, (_, index) => EMBEDDED_AGAIN - (59 - index) * RATE_PER_MINUTE);
  const changeHour = {
    version: 1, range: '1h', from: '2026-12-05T13:00:00Z', until: AT, stepSeconds: 60, covered: Array.from({ length: 60 }, () => 1), calls: [],
    index: { sources: lastHour.map(() => SOURCES), embedded: lastHour, pending: lastHour.map(value => SOURCES - 3 - value), pendingMax: lastHour.map(value => SOURCES - 3 - value), failed: lastHour.map(() => 3) }, marks: []
  };
  return [
    {
      name: 'chronicle-models', app: 'chronicle', selection: { range: '24h', purpose: 'all' }, open: [],
      summary: summary({ manifest: MANIFESTS.v33at256, source: 'reported', identity: { state: 'verified', at: before(AT, 12) }, adopted: adopted(MANIFESTS.v33at256, 'reported', '2026-11-18T09:42:00Z'), earlier: [older] },
        { minute: INDEX_MINUTE, sources: SOURCES, embedded: 5_812_440, pending: 0, failed: 3 }, ANNOTATION),
      history: { '24h': history('24h', chronicle, pairs(chronicle, minuteBusiest(chronicle.facts), { documents: 8, queries: 1 }), indexSeries(chronicle.series.back, SOURCES, 3), []) }
    },
    {
      name: 'chronicle-models-change', app: 'chronicle', selection: { range: '24h', purpose: 'all' }, open: [],
      summary: summary({
        manifest: MANIFESTS.v33at256, source: 'reported', identity: { state: 'verified', at: before(AT, 21) }, rebuilding: true, adopted: adopted(MANIFESTS.v33at256, 'reported', CHANGE_AT),
        earlier: [earlier(MANIFESTS.v32at768, 'reported', '2026-11-18T09:42:00Z', CHANGE_AT, 5_811_960), earlier(MANIFESTS.v31at768, 'reported', '2026-10-02T08:15:00Z', '2026-11-18T09:42:00Z', 5_204_118)]
      }, { minute: INDEX_MINUTE, sources: SOURCES, embedded: EMBEDDED_AGAIN, pending: 4_010_583, failed: 3 }, ANNOTATION),
      history: {
        '24h': history('24h', change, pairs(change, minuteBusiest(change.facts), { documents: 8, queries: 1 }), indexSeries(change.series.back, SOURCES, 3), [{ at: CHANGE_AT, id: MANIFESTS.v33at256.id }]),
        '1h': changeHour
      }
    },
    {
      name: 'haystack-models', app: 'haystack', selection: { range: '1h', purpose: 'queries' }, open: [],
      summary: summary({ manifest: MANIFESTS.v33at256, source: 'reported', identity: { state: 'verified', at: before(AT, 12) }, adopted: adopted(MANIFESTS.v33at256, 'reported', '2026-11-26T10:05:00Z'), earlier: [] },
        { minute: INDEX_MINUTE, sources: 412, embedded: 412, pending: 0, failed: 0 }, null),
      history: { '1h': (() => { const all = summed(haystack); return history('1h', haystack, [entry('embedding', 'queries', all.counts, all.times, all.rangeTimes, minuteBusiest(haystack.facts), 2)], indexSeries(haystack.series.back, index => 412 + Math.round(haystack.series.back[index]), 0), []); })() }
    },
    {
      name: 'haystack-models-held', app: 'haystack', selection: { range: '1h', purpose: 'all' }, open: [],
      summary: summary({ manifest: MANIFESTS.v32at768, source: 'reported', identity: { state: 'changed', since: '2026-12-05T11:48:00Z', reported: MANIFESTS.v33at256 }, adopted: adopted(MANIFESTS.v32at768, 'reported', '2026-11-26T10:05:00Z'), earlier: [] },
        { minute: INDEX_MINUTE, sources: 421, embedded: 412, pending: 9, failed: 0 }, null),
      history: { '1h': history('1h', held, [], indexSeries(held.series.back, index => 412 + held.series.back[index], 0), []) }
    },
    {
      name: 'manure-models', app: 'manure', selection: { range: '7d', purpose: 'all' }, open: ['latency'],
      summary: summary({
        manifest: declared(MANIFESTS.v33at768), source: 'declared', identity: { state: 'declared' }, adopted: adopted(MANIFESTS.v33at768, 'declared', '2026-12-02T10:00:00Z'),
        earlier: [earlier(declared(MANIFESTS.v32at768), 'declared', '2026-10-21T09:30:00Z', '2026-12-02T10:00:00Z', 18_102)]
      }, { minute: INDEX_MINUTE, sources: 18_264, embedded: 18_262, pending: 0, failed: 2 }, null),
      // Of a long range the answer knows the hour that held the busiest minute (the page names a minute of it).
      history: { '7d': history('7d', manure, pairs(manure, { calls: 16, from: '2026-12-02T10:00:00Z', seconds: 3600 }, { documents: 4, queries: 1 }), indexSeries(manure.series.back, 18_264, 2), [{ at: '2026-12-02T10:00:00Z', id: MANIFESTS.v33at768.id }]) }
    },
    { name: 'blabber-models-empty', app: 'blabber', selection: null, open: [], summary: summary(null, null, null), history: {} },
    // Page 1 with "Annotation" chosen in "Model": the summary, the embedding calls and the index are page 1's; the
    // annotation role's entries are this page's series.
    {
      name: 'chronicle-models-annotation', app: 'chronicle', selection: { range: '24h', role: 'annotation', purpose: 'all' }, open: [],
      summary: summary({ manifest: MANIFESTS.v33at256, source: 'reported', identity: { state: 'verified', at: before(AT, 12) }, adopted: adopted(MANIFESTS.v33at256, 'reported', '2026-11-18T09:42:00Z'), earlier: [older] },
        { minute: INDEX_MINUTE, sources: SOURCES, embedded: 5_812_440, pending: 0, failed: 3 }, ANNOTATION),
      history: {
        '24h': history('24h', chronicle, [...pairs(chronicle, minuteBusiest(chronicle.facts), { documents: 8, queries: 1 }), ...annotationEntries(annotation, minuteBusiest(annotation.facts), { annotation: 4, mcpTest: 1 })],
          indexSeries(chronicle.series.back, SOURCES, 3), [])
      }
    }
  ];
}

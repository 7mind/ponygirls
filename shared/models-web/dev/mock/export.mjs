// Writes, from the confirmed mockups of the Models view, what the comparison of the module with them reads:
//   <page>.json            the page's data as the answers of /api/models/v1 (answers.mjs)
//   <page>.expected.json   what the page shows (extract.js, run on the mockups' own page), with the differences on
//                          purpose applied and counted, and the vertical distances between its blocks
// The mockups are not kept in the repository; this is run once, by hand, with the path of their generator, in the
// pinned Chromium of the development shell, and its output is committed:
//   nix develop .#chronicle --command node shared/models-web/dev/mock/export.mjs /path/to/mockups/build.py
// A second run with the same mockups writes the same bytes.
import { execFileSync } from 'node:child_process';
import { readFileSync, writeFileSync } from 'node:fs';
import { createRequire } from 'node:module';
import { dirname, join } from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';
import { mockAnswers } from './answers.mjs';
import { extractView, measureDistances } from './extract.js';
import { niceScale } from '../../models-client.js';

const HERE = dirname(fileURLToPath(import.meta.url));
const VIEWPORT = { width: 1440, height: 900 };

// ---------------------------------------------------------------------------------------------
// MUST BE EQUAL: every item of a page's list, in order, after the differences below; the comparison itself is
// compare.mjs (texts and structures exactly; a chart's every x and every bar's width to one decimal, its y where its
// value scale is the mockups'). And the vertical distance between each two consecutive blocks of the view
// (extract.js, measureDistances), which no difference below changes: a distance does not depend on a block's height.
//
// DIFFERENT ON PURPOSE: each entry says which pages it touches and what the module shows instead; `apply` rewrites the
// mockups' list into what the module must show and returns how many items it changed.
const text = (items, kind, from, to) => { let count = 0; for (const item of items) if (item.kind === kind && item.text === from) { item.text = to; count++; } return count; };
const DIFFERENT_ON_PURPOSE = [
  {
    name: 'http-error', what: 'the legend\'s word for the failure name `model-http`, which is every status that is no answer: "HTTP error", not "HTTP 5xx"',
    apply: items => text(items, 'legend', 'HTTP 5xx', 'HTTP error')
  },
  {
    name: 'tokens-per-call', what: 'the mockups divide the tokens by all calls of the range, failed ones too; an answer\'s tokens are what the provider reported for completed calls, so the average is over the calls that reported them (`usageCalls`)',
    apply(items, page) {
      const average = page.tokensPerCall;
      return average === null ? 0 : text(items, 'tile-note', 'input and output · 8,853 per call on average', `input and output · ${average.toLocaleString('en-US')} per call on average`);
    }
  },
  {
    name: 'per-completed-call', what: 'an average names what it divides by, "per completed call on average": the tile beside it counts every call that ended, while texts and tokens are of completed calls',
    apply(items) { let count = 0; for (const item of items) if (item.kind === 'tile-note' && item.text.endsWith(' per call on average')) { item.text = item.text.replace(/ per call on average$/, ' per completed call on average'); count++; } return count; }
  },
  {
    name: 'hold-identity', what: 'version 1 of the answer has no time of the last check and of the last match during a hold: the card\'s row reads "another model since <time>"',
    apply: items => text(items, 'detail', 'matched until 11:47 UTC · checked 8 s ago', 'another model since 2026-12-05 11:48 UTC')
  },
  {
    name: 'annotation-since', what: 'version 1 of the answer has no time since which the annotation model is in use: the Annotation card has no row "In use since"',
    apply(items) {
      const card = items.findIndex(item => item.kind === 'card' && item.role === 'annotation');
      if (card < 0) return 0;
      const at = items.findIndex((item, index) => index > card && item.kind === 'term' && item.text === 'In use since');
      if (at < 0 || items[at + 1].kind !== 'detail') throw new Error('The Annotation card has no row "In use since" to leave out');
      items.splice(at, 2);
      return 2;
    }
  },
  {
    name: 'busiest-hour', what: 'of a long range (7 d, 30 d) the answer knows the hour that held the busiest minute, not the minute: "in the hour from <time> UTC"',
    apply: items => text(items, 'tile-note', 'Dec 2 10:14 UTC · at most 4 in flight', 'in the hour from Dec 2 10:00 UTC')
  },
  {
    name: 'in-flight-of-all', what: 'version 1 of the answer has the most calls in flight for a purpose, not for a role\'s purposes together: with Calls = All the tile "Busiest minute" gives the time alone',
    apply(items) { let count = 0; for (const item of items) if (item.kind === 'tile-note' && / UTC · at most \d+ in flight$/.test(item.text) && item.all === true) { item.text = item.text.replace(/ · at most \d+ in flight$/, ''); count++; } return count; }
  },
  {
    name: 'scale-top', what: 'the value scale follows one rule (models-client.js, niceScale); the mockups\' scales are written numbers, five of sixteen with a higher top: the scale\'s labels are the rule\'s and the y of that chart is not compared',
    apply(items, page) {
      let count = 0;
      for (const item of items) {
        if (item.kind !== 'chart' || item.empty.length > 0) continue;
        const largest = page.largest[item.label];
        if (largest === undefined) throw new Error(`No largest value is known for the chart "${item.label}"`);
        const labels = niceScale(largest.value, largest.whole).ticks.map(tick => tick.label);
        // The mockups draw the scale from the top's label down; the labels are compared as a set of texts by their place.
        const shown = item.yLabels.map(label => label[2]);
        if (labels.every(label => shown.includes(label))) { item.scale = 'mockups'; continue; }
        item.scale = 'rule'; item.yLabels = item.yLabels.map((label, index) => [label[0], label[1], labels[index]]); count++;
      }
      return count;
    }
  },
  {
    name: 'data-rows', what: 'the mockups draw 8 of the 168 rows of the open "Data" table; the module has them all, and the first 8 are compared',
    apply(items) { const open = items.findIndex(item => item.kind === 'data' && item.open); return open >= 0 && /^Data\s*168 rows/.test(items[open + 1].text) && items.some(item => item.kind === 'td') ? 1 : 0; }
  },
  {
    name: 'pieces', what: 'Chronicle\'s index counts the pieces of its published sessions, and its page calls one a "piece" (the owner\'s decision): the mockups\' "passage" is that dashboard\'s word for a problem passage of a session, which is another thing',
    apply(items, page) {
      if (page.app !== 'chronicle') return 0;
      let count = 0;
      for (const item of items) for (const member of ['text', 'label']) {
        if (typeof item[member] !== 'string' || !/passage/i.test(item[member])) continue;
        item[member] = item[member].replace(/Passage/g, 'Piece').replace(/passage/g, 'piece'); count++;
      }
      return count;
    }
  },
  {
    name: 'change-sentence', what: 'what a model change means for search in Chronicle, as its server decides it: a reader is refused a search for a text by its meaning while a session that the reader can read waits to be embedded again, and that refusal waits for no piece that is counted as found by words only; the mockups\' "return when everything you can see is embedded again" was written before that was decided',
    apply: items => text(items, 'paragraph', 'Semantic and hybrid search return when everything you can see is embedded again. Word search is not affected.',
      'A semantic or hybrid search for a text is refused while a session that you can read is waiting to be embedded again; word search is not affected. A piece counted as found by words only is not waited for: no search finds it by its meaning, and word search finds it, until it is embedded again.')
  },
  {
    name: 'words-only', what: 'Chronicle\'s third figure counts the pieces of every session that is published under another embedding space and is not waited for, one whose indexing failed and one that a job is indexing again alike: it reads "found by words only" with the amber dot, in the figures and in the bar\'s text alternative, and while it is above 0 a line under the figures says what holds of the conversations that it counts, with the usual cases as examples (the owner\'s decision of 2026-12-09; the figure is drawn in Manure artifact 981e8706030f4165d8c4f95cc84f3a67 with a line that listed the counted kinds, which the line here does not). The mockups\' pages draw "failed" in red and no line',
    apply(items, page) {
      if (page.app !== 'chronicle') return 0;
      const FIGURE = /^([\d,]+) failed$/, BAR = /, ([\d,]+) failed$/;
      let count = 0, above = false;
      for (const item of items) {
        if (typeof item.kind === 'string' && item.kind.startsWith('count:') && FIGURE.test(item.text)) {
          item.text = item.text.replace(FIGURE, '$1 found by words only'); count++;
          // A count above 0 has the amber dot of a count that is no failure (the class `status-warn`), not the red one.
          if (item.kind === 'count:status-danger') { item.kind = 'count:status-warn'; above = true; }
        } else if (item.kind === 'bar' && BAR.test(item.label)) { item.label = item.label.replace(BAR, ', $1 found by words only'); count++; }
      }
      if (!above) return count;
      // The line stands under the figures, whose last is the total.
      const total = items.findIndex(item => item.kind === 'count:total');
      if (total < 0) throw new Error('A page with a third figure above 0 has no total to put the line under');
      // No page of Chronicle is in a hold: the line names the model as the first figure of these pages does, "this model".
      items.splice(total + 1, 0, { kind: 'paragraph', text: 'Found by words only: these conversations\' published pieces are not embedded with this model, and the refusal after a model change does not wait for them, for example because their indexing failed, or because they changed or were retried and are queued or running again. Search here does not find them by meaning until they are published with this model. For your own failed jobs, see Activity.' });
      return count + 1;
    }
  }
];

// ---------------------------------------------------------------------------------------------

function run(buildPath) {
  const data = JSON.parse(execFileSync('python3', [join(HERE, 'series.py'), buildPath], { encoding: 'utf8', maxBuffer: 64 * 1024 * 1024 }));
  const pages = mockAnswers(data);
  for (const page of pages) writeFileSync(join(HERE, `${page.name}.json`), `${JSON.stringify({ name: page.name, app: page.app, selection: page.selection, open: page.open, summary: page.summary, history: page.history })}\n`);
  return { data, pages };
}
// The largest value each chart of a page draws, by the chart's text alternative: what the scale's rule is asked with.
function largestValues(name, data) {
  const page = data.pages[name];
  if (page === undefined) return {};
  const { series } = page, most = values => values.reduce((top, value) => (value === null ? top : Math.max(top, value)), 0);
  const stacked = series.calls.map((_, index) => data.kinds.reduce((sum, kind) => sum + series.fail[kind][index], 0));
  const unit = { 'chronicle-models': 'Passages', 'chronicle-models-change': 'Passages', 'haystack-models': 'Records', 'haystack-models-held': 'Records', 'manure-models': 'Artifacts', 'chronicle-models-annotation': 'Passages' }[name];
  return {
    'Latency in milliseconds: median, 95th and 99th percentile of each point. The same figures are in the table Data below.': { value: most(series.p99), whole: false },
    'Throughput in texts per second. The same figures are in the table Data below.': { value: most(series.thr), whole: false },
    'Throughput in tokens per second, input and output together. The same figures are in the table Data below.': { value: most(series.thr), whole: false },
    'Failed calls of each point, stacked by kind. The same figures are in the table Data below.': { value: most(stacked), whole: true },
    [`${unit} waiting to be embedded. The same figures are in the table Data below.`]: { value: most(series.back.map(Math.round)), whole: true }
  };
}

async function expectations(buildPath, { data, pages }) {
  const require = createRequire(new URL('../../../../chronicle/web/package.json', import.meta.url));
  const { chromium } = require('playwright-core');
  if (!process.env.PLAYWRIGHT_BROWSERS_PATH) throw new Error('Use the pinned Chromium environment (nix develop .#chronicle); no browser downloads.');
  const browser = await chromium.launch({ headless: true });
  const summary = [];
  try {
    const context = await browser.newContext({ viewport: VIEWPORT, deviceScaleFactor: 1 });
    for (const page of pages) {
      const tab = await context.newPage();
      await tab.goto(pathToFileURL(join(dirname(buildPath), `${page.name}.html`)).href, { waitUntil: 'load' });
      await tab.evaluate(() => document.fonts.ready);
      const items = await tab.evaluate(extractView);
      const distances = await tab.evaluate(measureDistances);
      await tab.close();
      // Which tile notes belong to a view of all purposes: the answer's entry `all` has no number in flight.
      const all = page.selection !== null && page.selection.purpose === 'all';
      for (const item of items) if (item.kind === 'tile-note') item.all = all;
      const purposeful = [];
      // What the differences are worked out from: the page's dashboard, each chart's largest value (by the mockups' own
      // text alternative of the chart), and the average the answer gives the tile "Tokens".
      const drawn = page.selection !== null && page.selection.role === 'annotation' ? page.history[page.selection.range].calls.find(entry => entry.role === 'annotation' && entry.purpose === page.selection.purpose) : null;
      const known = { app: page.app, largest: largestValues(page.name, data), tokensPerCall: drawn === null ? null : Math.round((drawn.range.inputTokens + drawn.range.outputTokens) / drawn.range.usageCalls) };
      for (const difference of DIFFERENT_ON_PURPOSE) { const count = difference.apply(items, known); if (count > 0) purposeful.push({ name: difference.name, what: difference.what, items: count }); }
      for (const item of items) delete item.all;
      writeFileSync(join(HERE, `${page.name}.expected.json`), `${JSON.stringify({ page: page.name, viewport: VIEWPORT, purposeful, items, distances })}\n`);
      summary.push(`${page.name}: ${items.length} items, ${distances.length} distances, ${purposeful.map(entry => `${entry.name} ${entry.items}`).join(', ') || 'no difference on purpose'}`);
    }
  } finally { await browser.close(); }
  return summary;
}

if (process.argv.length !== 3) throw new Error('usage: export.mjs /path/to/mockups/build.py');
const buildPath = process.argv[2];
readFileSync(buildPath);
const exported = run(buildPath);
for (const line of await expectations(buildPath, exported)) console.log(line);

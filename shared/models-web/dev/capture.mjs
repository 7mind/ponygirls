// Renders the harness to PNG for a person to look at beside the confirmed mockups: each page of the mockups at
// 1440 px under the mockups' shot name (<page>-1440.png), four of them at 390 px (<page>-390.png) and in the dark
// theme (<page>-dark-1440.png), and the page of the annotation model with its second purpose chosen. Whole pages. No gate of a check: what a picture shows that the suite cannot is
// distances, colours and line patterns (README, "The comparison with the mockups").
//   nix develop .#chronicle --command node shared/models-web/dev/capture.mjs <outDir> [name-prefix…]
import { mkdir } from 'node:fs/promises';
import { createRequire } from 'node:module';
import { join, resolve } from 'node:path';
import { startDevServer } from './serve.mjs';
import { MOCK_PAGES } from './scenarios.js';

const require = createRequire(new URL('../../../chronicle/web/package.json', import.meta.url));
const { chromium } = require('playwright-core');
if (!process.env.PLAYWRIGHT_BROWSERS_PATH) throw new Error('Use the pinned Chromium environment (nix develop .#chronicle); no browser downloads.');

const WIDE = { width: 1440, height: 900 }, PHONE = { width: 390, height: 844 };
const READY_TIMEOUT_MS = 10_000;
// The states also rendered narrow and dark: a model change with its notice and two cards, the hold, a declared
// identity with a mark in the charts and an open "Data", and the calls to the annotation model.
const ALSO = ['chronicle-models-change', 'haystack-models-held', 'manure-models', 'chronicle-models-annotation'];

const [directory, ...prefixes] = process.argv.slice(2);
if (directory === undefined) throw new Error('usage: node shared/models-web/dev/capture.mjs <outDir> [name-prefix…]');
const shots = [
  ...MOCK_PAGES.map(name => ({ file: `${name}-${WIDE.width}`, scenario: name, size: WIDE, theme: 'light' })),
  ...ALSO.flatMap(name => [{ file: `${name}-${PHONE.width}`, scenario: name, size: PHONE, theme: 'light' }, { file: `${name}-dark-${WIDE.width}`, scenario: name, size: WIDE, theme: 'dark' }]),
  { file: `chronicle-models-annotation-mcp-test-${WIDE.width}`, scenario: 'state-annotation-mcp-test', size: WIDE, theme: 'light' }
].filter(shot => prefixes.length === 0 || prefixes.some(prefix => shot.file.startsWith(prefix)));
if (shots.length === 0) throw new Error(`No capture is named like ${prefixes.join(', ')}`);

const out = resolve(directory);
await mkdir(out, { recursive: true });
const server = await startDevServer({ port: 0 });
const browser = await chromium.launch({ headless: true });
let failures = 0;
try {
  for (const shot of shots) {
    const context = await browser.newContext({ viewport: shot.size, deviceScaleFactor: 1 });
    const page = await context.newPage(), errors = [];
    page.on('pageerror', error => errors.push(error.message));
    try {
      await page.goto(`${server.origin}/?scenario=${shot.scenario}&theme=${shot.theme}`);
      await page.waitForFunction(() => document.documentElement.dataset.harnessReady === 'true', null, { timeout: READY_TIMEOUT_MS });
      // Every chart is drawn for the width it has.
      await page.waitForFunction(() => [...document.querySelectorAll('svg.chart')].every(chart => chart.viewBox.baseVal.width > 0 && Math.abs(chart.viewBox.baseVal.width - chart.getBoundingClientRect().width) < 0.01), null, { timeout: READY_TIMEOUT_MS });
      await page.evaluate(() => document.fonts.ready);
      const sideways = await page.evaluate(() => document.scrollingElement.scrollWidth > document.scrollingElement.clientWidth + 1);
      await page.screenshot({ path: join(out, `${shot.file}.png`), fullPage: true });
      if (errors.length > 0 || sideways) failures++;
      console.log(`${shot.file}.png${sideways ? ' | SCROLLS SIDEWAYS' : ''}${errors.length > 0 ? ` | ERRORS ${errors.join(' / ')}` : ''}`);
    } catch (cause) {
      failures++;
      console.log(`${shot.file} | FAILED ${cause.message.split('\n')[0]}`);
    } finally { await context.close(); }
  }
} finally { await browser.close(); await server.close(); }
console.log(`${shots.length - failures} of ${shots.length} captures written to ${out}`);
if (failures > 0) process.exitCode = 1;

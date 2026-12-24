// Behaviour of the production view in the pinned Chromium, over tests/fixture (DummyLive, invented data).
// Run by `npm run test:browser` after the build and the test compile. No network beyond this process's own server.
import { chromium } from 'playwright-core';
import { createServer } from 'node:http';
import { readFile, mkdir } from 'node:fs/promises';
import { fileURLToPath } from 'node:url';
import { join, extname, normalize } from 'node:path';

if (!process.env.PLAYWRIGHT_BROWSERS_PATH) throw new Error('Use the pinned Chromium (nix develop .#reins); no browser downloads.');
const web = fileURLToPath(new URL('..', import.meta.url));
const dist = join(web, 'dist/reins-web'), compiled = join(web, '.cache/test');
const shots = process.env.REINS_SHOTS_DIR ?? null;
const TYPES = { '.html': 'text/html', '.js': 'text/javascript', '.css': 'text/css', '.svg': 'image/svg+xml', '.woff2': 'font/woff2', '.txt': 'text/plain' };
const server = createServer(async (request, response) => {
  const path = normalize(new URL(request.url, 'http://x').pathname);
  const file = path === '/fixture.html' ? join(web, 'tests/fixture.html') : path.startsWith('/t/') ? join(compiled, path.slice(3)) : join(dist, path);
  try { const body = await readFile(file); response.writeHead(200, { 'Content-Type': TYPES[extname(file)] ?? 'application/octet-stream' }); response.end(body); }
  catch { response.writeHead(404); response.end(); }
});
await new Promise((resolve) => server.listen(0, '127.0.0.1', resolve));
const base = `http://127.0.0.1:${server.address().port}`;
const browser = await chromium.launch({ headless: true });
let failed = 0;
const only = process.argv[2] ?? null;

async function open(width, height) {
  const context = await browser.newContext({ viewport: { width, height } });
  const page = await context.newPage();
  const problems = [];
  page.on('pageerror', (error) => problems.push(`page error: ${error}`));
  page.on('console', (message) => { if (message.type() === 'error') problems.push(`console: ${message.text()}`); });
  page.on('request', (request) => { if (!request.url().startsWith(base)) problems.push(`foreign request: ${request.url()}`); });
  await page.goto(`${base}/fixture.html`);
  await page.waitForSelector('.r-row-item');
  return { page, problems, close: () => context.close() };
}
async function scenario(name, width, height, run) {
  if (only !== null && !name.includes(only)) return;
  const { page, problems, close } = await open(width, height);
  const check = (condition, what) => { if (!condition) throw new Error(what); };
  try {
    await run(page, check);
    check(problems.length === 0, problems.join('; '));
    console.log(`ok   ${name}`);
  } catch (error) { failed++; console.log(`FAIL ${name}\n     ${String(error.message ?? error).split('\n')[0]}`); if (shots !== null) { await mkdir(shots, { recursive: true }); await page.screenshot({ path: join(shots, `fail-${name.replace(/\W+/g, '-')}.png`) }); } }
  await close();
}
const text = (page, selector) => page.locator(selector).first().innerText();
const settle = (page) => page.waitForTimeout(60);
const draft = 'textarea[data-draft="item"]';
const primary = '.r-composer .r-btn-primary';

await scenario('phone triage: option, send, next item, counts', 390, 844, async (page, check) => {
  check(await text(page, '.r-tabbar .r-count') === '5', 'five waiting');
  await page.click('[data-key="p-tide/Q41"] >> button');
  await page.click('.r-opt >> nth=0');
  check(await page.inputValue(draft) === await page.evaluate(() => window.fixture.world.items[0].options[0]), 'the option fills the answer');
  await page.click(primary); await settle(page);
  check(await text(page, '.r-d-kicker .r-tag') === 'OA12', 'the next waiting item opens');
  const saved = await page.evaluate(() => window.fixture.world.items[0]);
  const receipt = await text(page, '.r-toast');
  check(receipt.includes(saved.id) && receipt.includes(`r${saved.rev}`), 'the toast names the saved revision');
  check(await text(page, '.r-tabbar .r-count') === '4', 'four left');
  const sent = await page.evaluate(() => window.fixture.live.calls.filter((call) => call.call === 'update'));
  check(sent.length === 1 && sent[0].key === 'p-tide/Q41', 'exactly one update was sent');
});

await scenario('the primary button is legible: its text contrasts with its ground (a cascade slip made it dark on blue)', 390, 844, async (page, check) => {
  await page.click('[data-key="p-tide/Q41"] >> button'); await page.click('.r-opt >> nth=0');
  const ratio = await page.evaluate(() => {
    const parse = (value) => value.match(/[\d.]+/g).slice(0, 3).map(Number);
    const lum = (c) => { const [r, g, b] = c.map((v) => { v /= 255; return v <= 0.03928 ? v / 12.92 : ((v + 0.055) / 1.055) ** 2.4; }); return 0.2126 * r + 0.7152 * g + 0.0722 * b; };
    const style = getComputedStyle(document.querySelector('.r-composer .r-btn-primary'));
    const a = lum(parse(style.color)), b = lum(parse(style.backgroundColor));
    return (Math.max(a, b) + 0.05) / (Math.min(a, b) + 0.05);
  });
  check(ratio >= 4.5, `contrast ${ratio.toFixed(2)}`);
});

await scenario('typing survives an unrelated snapshot: focus, caret, text and scroll stay', 1280, 800, async (page, check) => {
  await page.click(draft); await page.keyboard.type('Keep both');
  await page.evaluate(() => { const pane = document.querySelector('.r-pane-col'); pane.scrollTop = 40; });
  const before = await page.evaluate(() => document.querySelector('.r-pane-col').scrollTop);
  await page.evaluate(() => { const f = window.fixture; f.world.sessions[1].busy = true; f.world.items[2].status = 'viewed'; f.live.emit(); });
  await settle(page);
  await page.keyboard.type(' formats');
  check(await page.inputValue(draft) === 'Keep both formats', `text kept: ${await page.inputValue(draft)}`);
  check(await page.evaluate(() => document.activeElement?.matches('textarea[data-draft="item"]')), 'focus kept');
  check(await page.evaluate(() => document.querySelector('.r-pane-col').scrollTop) === before, 'scroll kept');
});

await scenario('remote text is text: no element is made from it', 1280, 800, async (page, check) => {
  await page.click('[data-key="p-lantern/Q7"] >> button'); await settle(page);
  check(await page.evaluate(() => window.__xss === undefined && document.querySelector('#main img, #main script, .r-opt b:not([class])') === null), 'no markup from remote text');
  check((await text(page, '.r-d-title')).includes('<img src=x'), 'the markup is shown as written');
  check(await page.evaluate(() => document.querySelectorAll('style, [style]:not(textarea), script:not([src])').length) === 0, 'no inline style or script in the document');
});

await scenario('a send that is not confirmed is never repeated; reading again decides', 1280, 800, async (page, check) => {
  await page.click('[data-key="p-tide/Q41"] >> button'); await settle(page);
  await page.keyboard.press('1');
  await page.evaluate(() => window.fixture.live.failNext('update', 'uncertain'));
  await page.click(primary); await settle(page);
  check(await page.locator('.r-composer [role="alert"] [data-act="reread"]').isVisible(), 'offer reconciliation after a lost reply');
  check(await page.locator(primary).isDisabled(), 'sending is held');
  await page.keyboard.press('Control+Enter'); await settle(page);
  check(await page.evaluate(() => window.fixture.live.calls.filter((call) => call.call === 'update').length) === 1, 'one update only');
  await page.click('[data-act="reread"]'); await settle(page);
  check(await page.locator('.r-composer [role="status"] [data-act="outcome-clear"]').isVisible(), 'unchanged item offers a return to the draft');
  check(await page.inputValue(draft) === await page.evaluate(() => window.fixture.world.items[0].options[0]), 'the text is still there');
});

await scenario('lost connection: stale is marked, sending paused, draft kept, retry asks for a refresh', 1280, 800, async (page, check) => {
  await page.fill(draft, 'x');
  await page.evaluate(() => { const f = window.fixture; f.world.connection = 'lost'; f.live.emit(); }); await settle(page);
  check(await page.locator('.r-stale-bar [data-act="retry"]').isVisible(), 'stale bar offers retry');
  check(await page.locator(primary).isDisabled(), 'cannot send');
  await page.keyboard.press('Control+Enter');
  check(await page.evaluate(() => window.fixture.live.calls.filter((call) => call.call === 'update').length) === 0, 'nothing sent while lost');
  await page.evaluate(() => { window.fixture.world.connection = 'live'; }); await page.click('[data-act="retry"]'); await settle(page);
  check(await page.inputValue(draft) === 'x' && !(await page.locator(primary).isDisabled()), 'draft kept and sending possible again');
});

await scenario('the last bridge of a project leaves: the open item freezes with its draft', 390, 844, async (page, check) => {
  await page.click('[data-key="p-lantern/Q7"] >> button'); await settle(page);
  await page.fill(draft, 'Quarantine it');
  await page.evaluate(() => { const f = window.fixture; f.world.sessions = f.world.sessions.filter((s) => s.project !== 'p-lantern'); f.world.items = f.world.items.filter((i) => i.project !== 'p-lantern'); f.live.emit(); }); await settle(page);
  check(await page.locator('.r-detail [role="alert"] [data-act="close-item"]').isVisible(), 'a disconnected project has a dismissible warning');
  check(await page.inputValue(draft) === 'Quarantine it' && await page.locator(primary).isDisabled(), 'draft kept, send off');
});

await scenario('INTERLEAVING 1: a newer revision arrives while an answer is drafted; nothing goes out against it unseen', 1280, 800, async (page, check) => {
  await page.click('[data-key="p-tide/Q41"] >> button'); await settle(page);
  await page.fill(draft, 'Keep the last row');
  await page.evaluate(() => { const f = window.fixture; const q = f.world.items[0]; q.rev = 3; q.context = 'CHANGED IN PI: only 2 duplicates remain.'; f.live.hold(); f.live.emit(); }); await settle(page);
  // r3 is known from the summary, its detail is not read yet: sending must be impossible.
  await page.click(draft); await page.keyboard.press('Control+Enter'); await settle(page);
  check(await page.evaluate(() => window.fixture.live.calls.filter((call) => call.call === 'update').length) === 0, 'no update while the new revision is unread');
  check(await page.locator(primary).isDisabled(), 'send is disabled while the new revision is unread');
  await page.evaluate(() => window.fixture.live.release()); await settle(page);
  check((await text(page, '.r-detail')).includes('CHANGED IN PI'), 'the new revision is shown');
  await page.click(draft); await page.keyboard.press('Control+Enter'); await settle(page);
  check(await page.evaluate(() => window.fixture.live.calls.filter((call) => call.call === 'update').length) === 0, 'a draft written against r2 is not sent against r3 without an explicit step');
  check(await page.inputValue(draft) === 'Keep the last row', 'the draft is kept');
  await page.click('[data-act="adopt"]'); await page.click(primary); await settle(page);
  check(await page.evaluate(() => window.fixture.live.calls.filter((call) => call.call === 'update').length) === 1, 'after the explicit step it is sent once');
});

await scenario('INTERLEAVING 1b: a staged dismissal does not survive a new revision; an older read does not pin stale detail', 1280, 800, async (page, check) => {
  await page.click('[data-key="p-tide/Q41"] >> button'); await settle(page);
  await page.click('[data-act="confirm-dismiss"]');
  await page.evaluate(() => { const f = window.fixture; f.live.hold(); window.__q = f.world.items[0]; });
  // A read of r2 is asked for and held; r3 arrives meanwhile.
  await page.evaluate(() => { const f = window.fixture; f.app.readDetail({ ...window.__q, activity: undefined }); window.__q.rev = 3; window.__q.context = 'THIRD REVISION'; f.live.emit(); });
  await page.evaluate(() => window.fixture.live.release()); await settle(page); await settle(page);
  check((await text(page, '.r-detail')).includes('THIRD REVISION'), 'the detail of the current revision is shown, not the older read');
  check(await page.locator('.r-composer .r-btn-danger').count() === 0, 'the staged dismissal is gone');
});

await scenario('INTERLEAVING 1c: answered elsewhere while a read is under way; the stale read fails, the new revision is read by itself, the typed text is kept as a follow-up draft', 1280, 800, async (page, check) => {
  await page.evaluate(() => window.fixture.live.hold());
  await page.click('[data-key="p-tide/Q41"] >> button');
  await page.click(draft); await page.keyboard.type('stale draft');
  await page.evaluate(() => { const f = window.fixture; const q = f.world.items[0]; q.rev = 3; q.status = 'answered'; q.answer = 'Answered in Pi'; f.live.failNext('read', 'conflict'); f.live.emit(); });
  await page.evaluate(() => { const f = window.fixture; f.live.release(); }); await settle(page); await settle(page);
  check((await text(page, '.r-detail')).includes('Answered in Pi'), 'the current revision was read without a click');
  check(await page.locator('.r-detail [data-act="read-item"]').count() === 0, 'no leftover read failure');
  check(await page.inputValue(draft) === 'stale draft', `the text is still on screen: "${await page.inputValue(draft)}"`);
  check(await page.locator('.r-composer [role="alert"] [data-act="adopt"]').isVisible(), 'the change requires explicit adoption');
  check(await page.locator(primary).isDisabled(), 'nothing can be sent before the explicit step');
  check(await page.evaluate(() => window.fixture.live.calls.filter((call) => call.call === 'update').length) === 0, 'nothing was sent');
});

await scenario('INTERLEAVING 2: two Pi processes with one session id are two targets; a reconnect is another target', 1280, 800, async (page, check) => {
  await page.evaluate(() => { const f = window.fixture; f.world.sessions.push({ ...f.world.sessions[1], key: 'route-9', busy: false }); f.live.emit(); });
  await page.click('.r-nav [data-v="sessions"]'); await settle(page);
  const rows = page.locator('.r-row-item:has-text("release-notes")');
  check(await rows.count() === 2, 'both are listed');
  await rows.nth(1).click(); await page.fill('textarea[data-draft="session"]', 'second process'); await page.click(primary); await settle(page);
  const calls = await page.evaluate(() => window.fixture.live.calls.filter((call) => call.call === 'prompt'));
  const second = await rows.nth(1).getAttribute('data-key');
  check(calls.length === 1 && calls[0].key === second, `the prompt goes to the clicked route (${second}), went to ${calls[0]?.key}`);
  // The route leaves and the same session returns on a new route: the old composer must not follow it.
  await page.fill('textarea[data-draft="session"]', 'typed before the reconnect');
  await page.evaluate((key) => { const f = window.fixture; const s = f.world.sessions.find((x) => x.key === key); s.key = 'route-10'; f.live.emit(); }, second); await settle(page);
  check(await page.locator('.r-composer [role="alert"]').isVisible() && await page.inputValue('.r-composer textarea[readonly]') === 'typed before the reconnect', 'the ended connection retains a read-only draft');
  check(await page.locator(primary).count() === 0, 'nothing can be sent from it');
  await page.keyboard.press('Control+Enter'); await settle(page);
  check(await page.evaluate(() => window.fixture.live.calls.filter((call) => call.call === 'prompt').length) === 1, 'no second prompt');
  await page.click('.r-row-item[data-key="route-10"]'); await settle(page);
  check(await page.inputValue('textarea[data-draft="session"]') === '', 'the returned session starts with an empty box');
});

await scenario('prompts: idle and working wording, refusal where prompts are off, receipt is not a claim of execution', 1280, 800, async (page, check) => {
  await page.click('.r-nav [data-v="sessions"]');
  await page.click('.r-row-item:has-text("release-notes")');
  const before = await text(page, primary), prompt = 'Draft the upgrade notes.';
  await page.fill('textarea[data-draft="session"]', prompt); await page.click(primary); await settle(page);
  check((await text(page, '.r-receipt')).includes(prompt) && await page.locator('.r-receipt .r-chip-ok').isVisible(), 'an idle submission has a receipt for its own text');
  check(before !== await text(page, primary), 'an idle prompt and busy follow-up have distinct actions');
  await page.click('.r-row-item:has-text("flaky-tests")');
  check(await page.locator('[data-act="prompt"]').count() === 0 && await page.locator('.r-composer .r-notice').isVisible(), 'prompts off is explained and cannot submit');
});

const pane = (page) => page.evaluate(() => { const p = document.querySelector('[data-tail]'); return { top: p.scrollTop, toEnd: p.scrollHeight - p.scrollTop - p.clientHeight }; });
// One more entry of a session, as its server would send it: a line of the assistant, or the output of a tool.
const say = (page, route, text, tool = '') => page.evaluate(([route, text, tool]) => {
  const f = window.fixture;
  f.arrived = (f.arrived ?? 9000) + 1;
  f.world.transcripts[route].push({ key: f.arrived, at: null, kind: tool === '' ? 'assistant' : 'output', label: tool, text, cut: false, failed: false });
  f.live.emit();
}, [route, text, tool]);
const tall = (lines) => Array.from({ length: lines }, (_, n) => `output line ${n}`).join('\n');
// Where an entry stands in the pane of messages, and the first entry that begins inside it.
const where = (page, key, edge = 'top') => page.evaluate(([key, edge]) => {
  const pane = document.querySelector('[data-tail]'), line = pane.querySelector(`.r-line[data-key="${key}"]`);
  return line === null ? null : Math.round(line.getBoundingClientRect()[edge] - pane.getBoundingClientRect().top);
}, [key, edge]);
const firstShown = (page) => page.evaluate(() => {
  const pane = document.querySelector('[data-tail]'), edge = pane.getBoundingClientRect().top;
  return [...pane.querySelectorAll('.r-line')].find((line) => line.getBoundingClientRect().top >= edge).dataset.key;
});
const openSession = async (page, name) => { await page.click('.r-nav [data-v="sessions"]'); await page.click(`.r-row-item:has-text("${name}")`); await settle(page); };

await scenario('a session shows its recent messages: newest at the end, the long ones folded, and the reader is not moved while reading back', 1280, 800, async (page, check) => {
  await page.click('.r-nav [data-v="sessions"]'); await page.click('.r-row-item:has-text("csv-import")'); await settle(page);
  check(await page.evaluate(() => window.fixture.live.watched) === 'route-1', 'the open session is the one asked for');
  const lines = page.locator('.r-tail-list .r-line');
  check(await lines.count() === await page.evaluate(() => window.fixture.world.transcripts['route-1'].length), 'every entry is listed');
  check(await lines.first().locator('.r-line-who').innerText() === 'You' && (await lines.last().innerText()).includes('Context compacted'), 'oldest first');
  check((await pane(page)).toEnd <= 1, 'the session opens at its newest message');
  check(await page.locator('.r-line-output[data-failed="true"] .r-line-who').innerText() === 'bash · failed', 'a failed tool is named as failed');
  const who = (kind, has) => page.locator(`.r-line-${kind}`, { hasText: has }).locator('.r-line-who').innerText();
  check(await who('call', 'path: src/import/csv.ts') === 'read' && (await who('output', 'const row0')).startsWith('read ') && await who('note', 'Context compacted') === 'compaction', 'a call is headed by its tool, an output by its tool and what it is, a note by its sort');
  check(await who('assistant', 'I will read how the importer') === 'Assistant' && await who('thinking', 'batches of 500') === 'Thinking', 'a reply and a thought are headed by what they are');
  check(await page.locator('.r-line-output', { hasText: 'const row0' }).locator('.r-line-cut').count() === 1 && await page.locator('.r-line-call .r-line-cut').count() === 0, 'only a shortened entry is marked');
  check(await lines.first().locator('time[data-at]').count() === 1, 'an entry has its age');

  const long = page.locator('.r-line-output', { hasText: 'const row0' }), short = page.locator('.r-line-call', { hasText: 'path: src/import/csv.ts' });
  check(await long.locator('.r-line-more').isVisible() && !(await short.locator('.r-line-more').isVisible()), 'only a text that does not fit offers the rest');
  check(await long.evaluate((li) => { const t = li.querySelector('.r-line-fold'); return t !== null && t.scrollHeight > t.clientHeight; }), 'the long output is folded');
  // Unfolded by a reader who is at the end, where new messages would otherwise keep the pane.
  const before = await pane(page);
  await long.locator('.r-line-more').evaluate((button) => button.click()); await settle(page);
  check(await long.locator('.r-line-fold').count() === 0 && await long.locator('.r-line-more').innerText() === 'Show less', 'all of it is shown on request');
  check(before.toEnd <= 1 && (await pane(page)).top === before.top, 'unfolding does not move the reader');

  await page.evaluate(() => { const p = document.querySelector('[data-tail]'); p.scrollTop = p.scrollHeight; });
  await say(page, 'route-1', 'A new message while the reader is at the end.'); await settle(page);
  check((await lines.last().innerText()).includes('A new message while') && (await pane(page)).toEnd <= 1, 'a reader at the end stays at the end');
  check(await long.locator('.r-line-more').innerText() === 'Show less', 'what was unfolded stays unfolded');
  await page.evaluate(() => { const f = window.fixture; f.world.connection = 'lost'; f.live.emit(); f.world.connection = 'live'; f.live.emit(); }); await settle(page);
  check(await long.locator('.r-line-more').innerText() === 'Show less', 'also when this page reconnects and is sent the tail again');
  await page.evaluate(() => { document.querySelector('[data-tail]').scrollTop = 120; });
  await say(page, 'route-1', 'Another one while the reader reads back.'); await settle(page);
  check((await pane(page)).top === 120, 'a reader who scrolled back is left where they read');
});

await scenario('a session\'s messages are text: no element is made from them', 1280, 800, async (page, check) => {
  await page.click('.r-nav [data-v="sessions"]'); await page.click('.r-row-item:has-text("flaky-tests")'); await settle(page);
  check(await page.evaluate(() => window.__xss === undefined && document.querySelector('.r-tail-list img, .r-tail-list script, .r-tail-list b') === null), 'no markup from a message');
  check((await text(page, '.r-line-user .r-line-text')).includes('<img src=x onerror='), 'a prompt is shown as written');
  check(await text(page, '.r-line-output .r-line-who') === '<b>bash</b> · output', 'a tool name is shown as written');
});

await scenario('messages belong to the open session: read when it opens, gone with its connection, kept while this page reconnects', 1280, 800, async (page, check) => {
  const watched = () => page.evaluate(() => window.fixture.live.watched);
  // A session without messages on screen says why, in words of its own for each reason, and shows no list.
  const said = new Map();
  const explained = async (reason) => {
    const words = await text(page, '[data-key="messages"]'), shown = await page.locator('.r-line, .r-tail-list').count();
    check(shown === 0 && ![...said.values()].includes(words), `${reason}: explained in words of its own, with no list (${shown} shown)`);
    said.set(reason, words);
  };
  await page.click('.r-nav [data-v="sessions"]');
  check(await watched() === null, 'nothing is asked for before a session is opened');
  await page.click('.r-row-item:has-text("release-notes")'); await settle(page);
  check(await watched() === 'route-2', 'the open session is asked for');
  await explained('a session that sent nothing');
  await page.click('.r-row-item:has-text("Session")'); await settle(page);
  check(await watched() === 'route-4', 'so is the next one');
  await explained('a session the server has not answered for yet');
  await page.click('.r-row-item:has-text("csv-import")'); await settle(page);
  await page.click('.r-nav [data-v="inbox"]'); await settle(page);
  check(await watched() === null, 'leaving the session ends the reading');
  await page.click('.r-nav [data-v="sessions"]'); await settle(page);
  check(await watched() === 'route-1' && await page.locator('.r-line').count() > 0, 'returning to it reads again');

  await page.evaluate(() => { const f = window.fixture; f.world.connection = 'lost'; f.live.emit(); }); await settle(page);
  check(await page.locator('.r-line').count() > 0, 'a lost connection of this page keeps what was read');
  await page.click('.r-row-item:has-text("flaky-tests")'); await settle(page);
  await explained('a session that was not read before the connection was lost');
  await page.click('.r-row-item:has-text("csv-import")'); await settle(page);
  await page.evaluate(() => { const f = window.fixture; f.world.connection = 'live'; f.world.sessions = f.world.sessions.filter((s) => s.key !== 'route-1'); f.live.emit(); }); await settle(page);
  await explained('a session that disconnected');
});

await scenario('a long session: a reader who scrolled back keeps their place and their selection while messages arrive and the oldest leave', 1280, 800, async (page, check) => {
  await openSession(page, 'csv-import');
  // As many entries as a tail holds, every tenth an output too long for its fold: from here each arrival drops the oldest.
  for (let n = 0; n < 200; n++) await say(page, 'route-1', n % 10 === 0 ? tall(30) : `Message ${n} of a long session.`, n % 10 === 0 ? 'bash' : '');
  await settle(page);
  const lines = page.locator('.r-tail-list .r-line');
  check(await lines.count() === 200 && (await pane(page)).toEnd <= 1, 'a full tail is shown, at its end');
  await page.evaluate(() => { const p = document.querySelector('[data-tail]'); p.scrollTop = Math.round(p.scrollHeight / 2); });
  const key = await firstShown(page), at = await where(page, key), oldest = await lines.first().getAttribute('data-key');
  await page.evaluate((key) => window.getSelection().selectAllChildren(document.querySelector(`.r-line[data-key="${key}"] .r-line-text`)), key);
  const selected = await page.evaluate(() => window.getSelection().toString());
  for (let n = 0; n < 3; n++) { await say(page, 'route-1', `Arrival ${n} while the reader reads back.`); await settle(page); }
  check(await lines.count() === 200 && await lines.first().getAttribute('data-key') !== oldest, 'the oldest entries left');
  check(await where(page, key) === at, `the entry being read stays where it was (${at} → ${await where(page, key)})`);
  check(selected !== '' && await page.evaluate(() => window.getSelection().toString()) === selected, 'a selected text stays selected');
  // This page's own connection drops and returns: the reader is where they were at each step, and so is a text
  // being typed. Then at the end: still at the end.
  const lose = (state) => page.evaluate((state) => { const f = window.fixture; f.world.connection = state; f.live.emit(); }, state);
  await page.focus('textarea[data-draft="session"]'); await page.keyboard.type('half a');
  for (const state of ['lost', 'live']) {
    await lose(state); await settle(page);
    check(await where(page, key) === at, `the entry being read stays where it was when the connection is ${state} (${at} → ${await where(page, key)})`);
  }
  await page.keyboard.type(' thought');
  check(await page.inputValue('textarea[data-draft="session"]') === 'half a thought', 'a text being typed keeps its focus across the reconnection');
  await page.evaluate(() => { const p = document.querySelector('[data-tail]'); p.scrollTop = p.scrollHeight; });
  for (const state of ['lost', 'live']) {
    await lose(state); await settle(page);
    check((await pane(page)).toEnd <= 1, `a reader at the end is at the end when the connection is ${state} (${(await pane(page)).toEnd} from it)`);
  }
  // Near the end but not at it, with folded texts above: a change elsewhere on the page leaves the reader alone.
  await page.evaluate(() => { const p = document.querySelector('[data-tail]'); p.scrollTop = p.scrollHeight - p.clientHeight - 60; });
  const near = await firstShown(page), nearAt = await where(page, near);
  await page.evaluate(() => { const f = window.fixture; f.world.sessions[1].busy = !f.world.sessions[1].busy; f.live.emit(); }); await settle(page);
  check(await where(page, near) === nearAt, `a reader near the end is not pushed back by a change elsewhere (${nearAt} → ${await where(page, near)})`);
});

await scenario('a text taller than the screen: unfolding keeps its beginning in place, folding it keeps the reader at it', 1280, 800, async (page, check) => {
  await openSession(page, 'csv-import');
  for (let n = 0; n < 40; n++) await say(page, 'route-1', `Message ${n} before the long output.`);
  await say(page, 'route-1', tall(80), 'make');
  for (let n = 0; n < 40; n++) await say(page, 'route-1', `Message ${n} after the long output.`);
  await settle(page);
  const long = page.locator('.r-line-output', { hasText: 'output line 0' }), key = await long.getAttribute('data-key'), more = long.locator('.r-line-more');
  // The clicks are the page's own: a driver that scrolls its target into view first would move the reader itself.
  await long.evaluate((line) => line.scrollIntoView({ block: 'start' }));
  const top = await where(page, key);
  await more.evaluate((button) => button.click()); await settle(page);
  check(await long.locator('.r-line-fold').count() === 0 && await where(page, key) === top, `unfolding keeps the beginning of the text where it was (${top} → ${await where(page, key)})`);
  check(await long.evaluate((line) => line.getBoundingClientRect().height > document.querySelector('[data-tail]').clientHeight), 'the text is taller than the pane');
  await more.evaluate((button) => button.scrollIntoView({ block: 'center' }));
  const end = await where(page, key, 'bottom');
  await more.evaluate((button) => button.click()); await settle(page);
  check(await long.locator('.r-line-fold').count() === 1 && await more.innerText() === 'Show all', 'it folds again');
  check(await where(page, key, 'bottom') === end, `the reader stays at the text they folded (${end} → ${await where(page, key, 'bottom')})`);
});

await scenario('a prompt sent from here is answered under its box, and the newest message stays in sight', 1280, 800, async (page, check) => {
  await openSession(page, 'csv-import');
  for (let n = 0; n < 40; n++) await say(page, 'route-1', `Message ${n} of the session.`);
  await settle(page);
  const newestInSight = () => page.evaluate(() => {
    const pane = document.querySelector('[data-tail]'), edge = pane.getBoundingClientRect(), box = [...pane.querySelectorAll('.r-line')].at(-1).getBoundingClientRect();
    return box.top >= edge.top && box.bottom <= edge.bottom + 1;
  });
  for (const prompt of ['A first prompt.', tall(40)]) { await page.fill('textarea[data-draft="session"]', prompt); await page.click(primary); await settle(page); }
  const receipt = await text(page, '.r-receipt');
  check(await page.locator('.r-receipt').count() === 1 && receipt.includes('output line 0') && !receipt.includes('A first prompt.'), 'the last prompt has its receipt, and only the last');
  check((await pane(page)).toEnd <= 1 && await newestInSight(), 'the newest message is still the end of what is read');
  check(await page.evaluate(() => document.querySelector('.r-composer').getBoundingClientRect().height < window.innerHeight / 2), 'a long prompt does not take the screen with its receipt');
});

await scenario('a phone turned on its side shows the open session with its messages, also after a look at the list', 390, 844, async (page, check) => {
  await page.click('.r-tabbar [data-v="sessions"]'); await page.click('.r-row-item:has-text("csv-import")'); await settle(page);
  await page.click('.r-detail-bar .r-back'); await settle(page);
  check(!(await page.locator('.r-line').first().isVisible()), 'the list covers the session on a narrow screen');
  // What arrives meanwhile is laid out without a box: nothing can be measured or scrolled until the pane shows.
  await say(page, 'route-1', tall(30), 'bash'); await settle(page);
  await page.setViewportSize({ width: 844, height: 390 }); await settle(page);
  check(await page.locator('.r-line').first().isVisible() && await page.locator('.r-row-item:has-text("csv-import")').isVisible(), 'side by side, the session has its messages');
  const arrived = page.locator('.r-line-output', { hasText: 'output line 0' });
  check(await arrived.locator('.r-line-more').isVisible() && (await pane(page)).toEnd <= 1, 'when it comes into view it is measured and stands at its newest message');
});

await scenario('tailnet: the key leaves the page once, the field is emptied, a failed enrollment must be removed first', 1280, 900, async (page, check) => {
  await page.click('.r-nav [data-v="hosts"]'); await settle(page);
  await page.click('[data-act="tn-form"]');
  await page.fill('#r-tn-key', 'synthetic-key-for-the-test'); await page.click('[data-act="tn-join"]'); await settle(page);
  check(await page.evaluate(() => !document.documentElement.outerHTML.includes('synthetic-key-for-the-test')), 'the key is nowhere in the document');
  check(await page.locator('[aria-label="Tailnet"] .r-spin').isVisible(), 'connecting is shown');
  await page.evaluate(() => { window.fixture.world.network = { state: 'failed', url: '', failure: null, detail: null }; }); await page.waitForTimeout(2300);
  check(await page.locator('[aria-label="Tailnet"] [role="alert"]').isVisible(), 'show the failed enrollment');
  check(await page.locator('[data-act="tn-form"]').count() === 0, 'a failed enrollment must be removed before offering a second key');
  await page.click('[data-act="tn-disconnect"]'); await page.click('[data-act="dialog-ok"]');
  await page.waitForSelector('[data-act="tn-form"]');
  check(await page.evaluate(() => window.fixture.world.network.state === 'off'), 'explicit removal frees the enrollment slot');
});

await scenario("tailnet: a failure's reason changes the explanation; a refusal quotes the tailnet as text, and its long words wrap", 320, 640, async (page, check) => {
  const failedWith = async (failure, detail) => {
    await page.evaluate((network) => { window.fixture.world.network = network; }, { state: 'failed', url: '', failure, detail });
    await page.click('.r-tabbar [data-v="sessions"]'); await page.click('.r-tabbar [data-v="hosts"]'); await settle(page);
    return text(page, '[aria-label="Tailnet"] [role="alert"]');
  };
  const unexplained = await failedWith(null, null);
  check(await failedWith('unreachable', null) !== unexplained, 'a reason gives its own explanation');
  check(await page.locator('[data-act="tn-disconnect"]').count() === 1 && await page.locator('[data-act="tn-form"]').count() === 0, 'an explained failure must be removed first, too');
  const words = `<img src=x onerror="window.__xss=1"> ${'k'.repeat(160)}`;
  check((await failedWith('refused', words)).includes(words), "the tailnet's words are shown as they came");
  check(await page.evaluate(() => window.__xss === undefined && document.querySelector('[aria-label="Tailnet"] img') === null), 'they are text, never markup');
  check(await page.evaluate(() => { const box = document.querySelector('[aria-label="Tailnet"] code').getBoundingClientRect(); return box.left >= 0 && box.right <= innerWidth; }), 'a long word from the tailnet wraps inside the card');
  await failedWith('refused', null);
  check(await page.locator('[aria-label="Tailnet"] code').count() === 0, 'a refusal without words quotes nothing');
});

await scenario('tailnet: leaving Hosts does not strand a connecting or stale node', 390, 844, async (page, check) => {
  const hosts = '.r-tabbar [data-v="hosts"]';
  await page.evaluate(() => { window.fixture.world.network = { state: 'connecting', url: '', failure: null, detail: null }; });
  await page.click(hosts); await settle(page);
  await page.click('.r-tabbar [data-v="sessions"]');
  await page.evaluate(() => { window.fixture.world.network = { state: 'online', url: 'https://node.example.test', failure: null, detail: null }; });
  await page.click(hosts); await settle(page);
  check((await text(page, '[aria-label="Tailnet"]')).includes('https://node.example.test'), 'returning to Hosts reads the latest network state');
});

const misplaced = (page) => page.evaluate(() => {
  const out = [], vw = innerWidth, vh = innerHeight;
  if (document.documentElement.scrollWidth > vw) out.push(`document ${document.documentElement.scrollWidth}>${vw}`);
  for (const el of document.querySelectorAll('#main *')) { const r = el.getBoundingClientRect(); if (r.width === 0 || getComputedStyle(el).visibility === 'hidden') continue; if (r.right > vw + 0.5 || r.left < -0.5) { out.push(`outside: ${el.className} ${Math.round(r.left)}..${Math.round(r.right)}`); break; } }
  for (const el of document.querySelectorAll('.r-composer, .r-tabbar')) { const r = el.getBoundingClientRect(); if (r.height > 0 && r.bottom > vh + 1) out.push(`${el.className} below the viewport`); }
  return out;
});
for (const [width, height] of [[320, 640], [390, 844], [1280, 800]]) {
  await scenario(`layout ${width}: nothing overflows sideways, the composer and the tab bar stay on screen`, width, height, async (page, check) => {
    for (const step of [null, '[data-key="p-tide/Q41"] >> button', '.r-tabbar [data-v="sessions"], .r-nav [data-v="sessions"]', '.r-tabbar [data-v="hosts"], .r-nav [data-v="hosts"]']) {
      if (step !== null) { if (width <= 720 && step.includes('Q41')) await page.click(step); else if (!step.includes('Q41')) { const back = page.locator('.r-detail-bar .r-back:visible'); if (await back.count()) await back.first().click(); await page.locator(step).locator('visible=true').first().click(); } await settle(page); }
      const found = await misplaced(page);
      check(found.length === 0, found.join('; '));
      if (shots !== null) { await mkdir(shots, { recursive: true }); await page.screenshot({ path: join(shots, `view-${width}-${['inbox', 'item', 'sessions', 'hosts'][[null, 'Q41', 'sessions', 'hosts'].findIndex((k) => (k === null ? step === null : step?.includes(k)))]}.png`) }); }
    }
  });
}

for (const [width, height] of [[320, 640], [390, 844], [1280, 800]]) {
  await scenario(`layout ${width}: a session's messages wrap inside the page, whatever a tool wrote`, width, height, async (page, check) => {
    await page.evaluate(() => { const f = window.fixture; f.world.transcripts['route-1'].push(
      { key: 9900, at: null, kind: 'call', label: 'tool_'.repeat(25), text: `path: /${'very-long-directory-name/'.repeat(30)}file.ts`, cut: false, failed: false },
      { key: 9901, at: f.world.transcripts['route-1'][0].at, kind: 'output', label: 'bash', text: 'x'.repeat(900), cut: true, failed: true }); });
    await page.locator('.r-tabbar [data-v="sessions"], .r-nav [data-v="sessions"]').locator('visible=true').first().click();
    await page.click('.r-row-item:has-text("csv-import")'); await settle(page);
    check(await page.locator('.r-line').count() > 9, 'the messages are on screen');
    const found = await misplaced(page);
    check(found.length === 0, found.join('; '));
    if (shots !== null) { await mkdir(shots, { recursive: true }); await page.screenshot({ path: join(shots, `view-${width}-session.png`) }); }
  });
}

await browser.close();
server.close();
console.log(failed === 0 ? 'all browser scenarios pass' : `${failed} scenario(s) failed`);
process.exit(failed === 0 ? 0 : 1);

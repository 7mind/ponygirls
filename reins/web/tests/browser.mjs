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

for (const [width, height] of [[320, 640], [390, 844], [1280, 800]]) {
  await scenario(`layout ${width}: nothing overflows sideways, the composer and the tab bar stay on screen`, width, height, async (page, check) => {
    for (const step of [null, '[data-key="p-tide/Q41"] >> button', '.r-tabbar [data-v="sessions"], .r-nav [data-v="sessions"]', '.r-tabbar [data-v="hosts"], .r-nav [data-v="hosts"]']) {
      if (step !== null) { if (width <= 720 && step.includes('Q41')) await page.click(step); else if (!step.includes('Q41')) { const back = page.locator('.r-detail-bar .r-back:visible'); if (await back.count()) await back.first().click(); await page.locator(step).locator('visible=true').first().click(); } await settle(page); }
      const found = await page.evaluate(() => {
        const out = [], vw = innerWidth, vh = innerHeight;
        if (document.documentElement.scrollWidth > vw) out.push(`document ${document.documentElement.scrollWidth}>${vw}`);
        for (const el of document.querySelectorAll('#main *')) { const r = el.getBoundingClientRect(); if (r.width === 0 || getComputedStyle(el).visibility === 'hidden') continue; if (r.right > vw + 0.5 || r.left < -0.5) { out.push(`outside: ${el.className} ${Math.round(r.left)}..${Math.round(r.right)}`); break; } }
        for (const el of document.querySelectorAll('.r-composer, .r-tabbar')) { const r = el.getBoundingClientRect(); if (r.height > 0 && r.bottom > vh + 1) out.push(`${el.className} below the viewport`); }
        return out;
      });
      check(found.length === 0, found.join('; '));
      if (shots !== null) { await mkdir(shots, { recursive: true }); await page.screenshot({ path: join(shots, `view-${width}-${['inbox', 'item', 'sessions', 'hosts'][[null, 'Q41', 'sessions', 'hosts'].findIndex((k) => (k === null ? step === null : step?.includes(k)))]}.png`) }); }
    }
  });
}

await browser.close();
server.close();
console.log(failed === 0 ? 'all browser scenarios pass' : `${failed} scenario(s) failed`);
process.exit(failed === 0 ? 0 : 1);

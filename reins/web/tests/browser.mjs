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
  const file = path === '/fixture.html' ? join(web, 'tests/fixture.html')
    : path.startsWith('/t/ui/') ? join(dist, 'assets', path.slice(3))
    : path.startsWith('/t/') ? join(compiled, path.slice(3))
    : join(dist, path);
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
  check(await text(page, '.r-tabbar .r-count') === '5' && (await page.title()).includes('5'), 'five waiting, in the tab bar and in the title of the browser tab');
  await page.click('[data-key="p-tide/Q41"] >> button');
  await page.click('.r-opt >> nth=0');
  check(await page.inputValue(draft) === await page.evaluate(() => window.fixture.world.items[0].options[0]), 'the option fills the answer');
  await page.click(primary); await settle(page);
  check(await text(page, '.r-d-kicker .r-tag') === 'OA12', 'the next waiting item opens');
  const saved = await page.evaluate(() => window.fixture.world.items[0]);
  const receipt = await text(page, '.r-toast');
  check(await page.locator('.r-toast[data-failed="true"]').count() === 0, 'what was done is not marked as failed');
  check(receipt.includes(saved.id) && receipt.includes(`r${saved.rev}`), 'the toast names the saved revision');
  check(await text(page, '.r-tabbar .r-count') === '4' && (await page.title()).includes('4') && !(await page.title()).includes('5'), 'four left, in both places');
  const sent = await page.evaluate(() => window.fixture.live.calls.filter((call) => call.call === 'update'));
  check(sent.length === 1 && sent[0].key === 'p-tide/Q41', 'exactly one update was sent');
  await page.click('.r-toast [data-act="open-item"]'); await settle(page);
  check(await text(page, '.r-d-kicker .r-tag') === 'Q41' && await page.inputValue(draft) === '', `an answer that was saved is not left as a draft: "${await page.inputValue(draft)}"`);
  await page.click('.r-detail-bar .r-back'); await settle(page);
  // Signed out, or another account's: the page that goes takes its count out of the tab's title.
  await page.evaluate(() => window.fixture.app.dispose());
  check(!/\d/.test(await page.title()), `nothing of the account is left in the title: ${await page.title()}`);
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
  // A session without a name is called by its first prompt, which is remote text too.
  await page.click('.r-nav [data-v="sessions"]'); await page.click('.r-row-item:has-text("Compare the two parsers")'); await settle(page);
  check(await page.evaluate(() => window.__xss === undefined && document.querySelector('#main img, #main script') === null), 'no markup from what a session is called');
  check((await text(page, '.r-row-item[aria-current="true"] .r-sess-name')).includes('<img src=x') && (await text(page, '.r-s-title')).includes('<img src=x'), 'a first prompt is shown as written, in the list and above the session');
});

await scenario('a session is listed by what it is called, with where it runs, what it does and since when; never by its id', 1280, 800, async (page, check) => {
  await page.click('.r-nav [data-v="sessions"]'); await settle(page);
  const world = await page.evaluate(() => window.fixture.world.sessions);
  const [csv, notes, flaky, scratch] = world;
  const groups = await page.locator('.r-pane-list section').evaluateAll((sections) => sections.map((section) => [section.querySelector('.r-group-head strong').textContent, [...section.querySelectorAll('.r-sess-name')].map((name) => name.textContent)]));
  check(JSON.stringify(groups) === JSON.stringify([[`${csv.user}@${csv.host}`, [csv.name, flaky.name, notes.name]], [`${scratch.user}@${scratch.host}`, [scratch.firstMessage]]]),
    `by user and host, the newest first, a session without a name by its first prompt: ${JSON.stringify(groups)}`);
  const list = await text(page, '.r-pane-list');
  check(world.every((session) => !list.includes(session.id)), 'no row shows a session id');
  const row = (session) => page.locator(`.r-pane-list .r-row-item[data-key="${session.key}"]`);
  check(await row(flaky).locator('.r-path').getAttribute('title') === flaky.cwd && (await row(flaky).locator('.r-path').innerText()).replace(/\s/g, '') === flaky.cwd, 'the directory is there whole, however it is shortened on screen');
  check((await row(csv).locator('.r-ri-age').innerText()).includes('4m00s') && (await row(notes).locator('.r-ri-age').innerText()).includes('9m'), 'a session says for how long it has worked or rested');
  // The start as the reader's clock shows it: the fixture's reader is an hour east of UTC.
  const local = new Date(csv.started + 60 * 60_000).toISOString().slice(11, 16);
  check((await row(csv).locator('.r-sess-start').innerText()).includes(local), `the start is in the reader's time (${local}): ${await row(csv).locator('.r-sess-start').innerText()}`);
  // A chip is an exception: something waits, or the session does not share or take what others do.
  const chips = async (session) => [await row(session).locator('.r-chip-warn').count(), await row(session).locator('.r-chip-line').count()];
  check(JSON.stringify([await chips(csv), await chips(flaky), await chips(scratch)]) === JSON.stringify([[1, 0], [1, 1], [0, 1]]), 'chips only for what waits and for what a session does not share or take');
  // The id is with the open session: short on screen, whole on the clipboard.
  await row(notes).click(); await settle(page);
  await page.click('.r-s-id [data-act="copy"]'); await settle(page);
  check(JSON.stringify(await page.evaluate(() => window.fixture.copied)) === JSON.stringify([notes.id]), 'the whole id is copied');
});

await scenario('a session is renamed from here: the name goes once to the session on screen, an empty one takes the name away, a name that was not confirmed is not shown as set', 1280, 800, async (page, check) => {
  const renames = () => page.evaluate(() => window.fixture.live.calls.filter((call) => call.call === 'rename').map((call) => [call.key, call.text]));
  const same = (a, b) => JSON.stringify(a) === JSON.stringify(b);
  const field = 'input[data-draft="rename"]', title = '.r-s-title', listed = '.r-row-item[aria-current="true"] .r-sess-name', begin = '[data-act="rename-open"]';
  const focused = (selector) => page.evaluate((selector) => document.activeElement?.matches(selector) === true, selector);
  await page.click('.r-nav [data-v="sessions"]'); await page.click('.r-row-item[data-key="route-2"]'); await settle(page);
  const old = await text(page, title);
  await page.click(begin);
  check(await page.inputValue(field) === old && await focused(field), 'the box opens with the name, ready to be typed over');
  // The name is typed while an unrelated snapshot arrives.
  await page.fill(field, '  notes for 2.8');
  await page.evaluate(() => { const f = window.fixture; f.world.sessions[0].busy = false; f.live.emit(); }); await settle(page);
  await page.keyboard.type('!');
  check(await page.inputValue(field) === '  notes for 2.8!' && await focused(field), 'typing a name survives an unrelated snapshot');
  // The Enter that accepts a word of an input method is that method's: marked as composing, or in Safari by its key code.
  await page.evaluate((selector) => { const input = document.querySelector(selector); for (const init of [{ isComposing: true }, { keyCode: 229 }]) input.dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter', bubbles: true, cancelable: true, ...init })); }, field); await settle(page);
  check((await renames()).length === 0 && await page.locator(field).count() === 1, 'a key of an input method neither saves nor closes');
  await page.keyboard.press('Enter'); await settle(page);
  check(same(await renames(), [['route-2', 'notes for 2.8!']]), `Enter sends the name, without the space around it, to the open session: ${JSON.stringify(await renames())}`);
  check(await page.locator(field).count() === 0 && await text(page, title) === 'notes for 2.8!' && await text(page, listed) === 'notes for 2.8!', 'the session is called that, above its messages and in the list');
  check(await focused(begin), 'the keyboard is back at the button that began it');
  // Escape, and a name that is the one it has, send nothing.
  await page.keyboard.press('Enter'); await page.fill(field, 'something else'); await page.keyboard.press('Escape'); await settle(page);
  check(await page.locator(field).count() === 0 && await focused(begin), 'Escape closes the box');
  await page.click(begin); await page.keyboard.press('Enter'); await settle(page);
  check((await renames()).length === 1 && await page.locator(field).count() === 0 && await text(page, title) === 'notes for 2.8!', 'Escape and an unchanged name send nothing');

  // An empty name takes the name away: the session is called by its first prompt again.
  await page.click('.r-row-item[data-key="route-1"]'); await settle(page);
  await page.click(begin); await page.fill(field, '   '); await page.click('[data-act="rename-save"]'); await settle(page);
  const first = await page.evaluate(() => window.fixture.world.sessions[0].firstMessage);
  check(same((await renames()).at(-1), ['route-1', '']) && await text(page, title) === first && await text(page, listed) === first, 'an empty name takes the name away');

  // A session that takes no prompts takes a name. One that Pi did not confirm is not shown as set, and the text stays.
  await page.click('.r-row-item[data-key="route-3"]'); await settle(page);
  const before = await text(page, title);
  await page.click(begin); await page.fill(field, 'scheduler');
  await page.evaluate(() => window.fixture.live.failNext('rename', 'uncertain'));
  await page.keyboard.press('Enter'); await settle(page);
  check(same((await renames()).at(-1), ['route-3', 'scheduler']), 'the name is sent to a session with prompts off');
  check(await page.inputValue(field) === 'scheduler' && await page.locator('.r-rename [role="alert"]').isVisible() && await text(page, listed) === before, 'a name that was not confirmed is said, the text kept, the old name shown');
  check(await focused(field), 'and the keyboard is in the box again');
  // The box belongs to the session it was opened for.
  await page.click('.r-row-item[data-key="route-2"]'); await settle(page);
  await page.click('.r-row-item[data-key="route-3"]'); await settle(page);
  check(await page.locator(field).count() === 0 && (await renames()).length === 3, 'a box left behind is closed, and nothing was sent from it');
  // A name that was not set is said also when its box is no longer on screen: the person opened another session
  // before the answer came, or the session left without answering.
  const unanswered = async (leave) => {
    await page.click('.r-row-item[data-key="route-2"]'); await settle(page);
    await page.click(begin); await page.fill(field, 'never confirmed');
    await page.evaluate(() => { const f = window.fixture; f.live.hold(); f.live.failNext('rename', 'uncertain'); });
    await page.keyboard.press('Enter'); await settle(page);
    await leave(); await settle(page);
    await page.evaluate(() => window.fixture.live.release()); await settle(page);
    // Said once, and not with the mark of something done.
    return await page.locator('.r-toast').count() === 1 && await page.locator('.r-toast[data-failed="true"]').count() === 1;
  };
  check(await unanswered(() => page.click('.r-row-item[data-key="route-1"]')) && await page.locator(field).count() === 0, 'said when another session was opened meanwhile');
  await page.waitForFunction(() => document.querySelector('.r-toast') === null);
  const second = await page.evaluate(() => window.fixture.world.sessions.find((session) => session.key === 'route-2'));
  check(await unanswered(() => page.evaluate(() => { const f = window.fixture; f.world.sessions = f.world.sessions.filter((session) => session.key !== 'route-2'); f.live.emit(); })), 'said when the session left before it answered');
  await page.evaluate((session) => { const f = window.fixture; f.world.sessions.push(session); f.live.emit(); }, second);
  await page.waitForFunction(() => document.querySelector('.r-toast') === null);
  // On a narrow screen the list can stand over the session whose name is being set: said over it, and the box
  // has the name and what became of it when the session is opened again.
  await page.setViewportSize({ width: 390, height: 844 }); await settle(page);
  await page.click('.r-s-head .r-back'); await settle(page);
  check(await unanswered(() => page.click('.r-s-head .r-back')) && !(await page.locator(field).isVisible()), 'said when a narrow screen shows the list over it');
  await page.click('.r-row-item[data-key="route-2"]'); await settle(page);
  check(await page.inputValue(field) === 'never confirmed' && await page.locator('.r-rename [role="alert"]').isVisible(), 'and the box still says it when the session is opened again');
  await page.click('[data-act="rename-cancel"]');
  await page.setViewportSize({ width: 1280, height: 800 }); await settle(page);
  await page.waitForFunction(() => document.querySelector('.r-toast') === null);
  await page.click('.r-row-item[data-key="route-3"]'); await settle(page);
  const sent = (await renames()).length;
  // A name being written when this page loses its connection is not sent, and stays in its box.
  await page.click(begin); await page.fill(field, 'written before the connection was lost');
  await page.evaluate(() => { const f = window.fixture; f.world.connection = 'lost'; f.live.emit(); }); await settle(page);
  await page.keyboard.press('Enter'); await settle(page);
  check((await renames()).length === sent && await page.inputValue(field) === 'written before the connection was lost' && await page.locator('[data-act="rename-save"]').isDisabled(), 'nothing is renamed while this page reconnects, and the name written stays');
  await page.keyboard.press('Escape'); await settle(page);
  check(await page.locator(begin).isDisabled(), 'nor is a box opened then');
});

await scenario('beside the list a wide screen opens the first session; j and k move through the list in its order', 1280, 800, async (page, check) => {
  const current = () => page.locator('.r-row-item[aria-current="true"]').getAttribute('data-key');
  const watched = () => page.evaluate(() => window.fixture.live.watched);
  const box = 'textarea[data-draft="session"]';
  await page.click('.r-nav [data-v="sessions"]'); await settle(page);
  const order = await page.locator('.r-pane-list .r-row-item').evaluateAll((rows) => rows.map((row) => row.dataset.key));
  check(order.length === 4 && await current() === order[0] && await page.locator('.r-s-title').isVisible(), 'the first session is open');
  // It was not tapped: a screen that turns narrow now shows the list, not that session over it.
  await page.setViewportSize({ width: 390, height: 844 }); await settle(page);
  check(await page.locator('.r-pane-list .r-row-item').first().isVisible() && !(await page.locator('.r-s-title').isVisible()), 'turned narrow, the list is what shows');
  await page.setViewportSize({ width: 1280, height: 800 }); await settle(page);
  await page.keyboard.press('j'); await page.keyboard.press('j'); await settle(page);
  check(await current() === order[2] && await watched() === order[2], 'j goes down, and the session reached is the one read');
  await page.keyboard.press('k'); await settle(page);
  check(await current() === order[1], 'k goes up');
  for (let n = 0; n < 9; n++) await page.keyboard.press('j');
  await settle(page);
  check(await current() === order[3], 'the list ends at its last session');
  await page.focus(box); await page.keyboard.type('jk'); await settle(page);
  check(await current() === order[3] && await page.inputValue(box) === 'jk', 'a letter typed into a text is a letter');
  // A session that disconnected stays on screen with what was typed for it, also after a look elsewhere.
  await page.evaluate((key) => { const f = window.fixture; f.world.sessions = f.world.sessions.filter((session) => session.key !== key); f.live.emit(); }, order[3]); await settle(page);
  await page.click('.r-nav [data-v="inbox"]'); await page.click('.r-nav [data-v="sessions"]'); await settle(page);
  check(await page.inputValue('.r-composer textarea[readonly]') === 'jk' && await watched() === null, 'a session that left is not replaced by another while its unsent text is there');
});

await scenario('a filter above many sessions narrows the list by what is typed, and only the list: the open session, the count of all and what is sent stay', 1280, 800, async (page, check) => {
  const field = 'input[data-draft="filter"]', clear = '[data-act="filter-clear"]';
  const rows = () => page.locator('.r-pane-list .r-row-item').evaluateAll((rows) => rows.map((row) => row.dataset.key).join(' '));
  const groups = () => page.locator('.r-pane-list section').evaluateAll((sections) => sections.map((section) => `${section.querySelector('.r-group-head strong').textContent} ${section.querySelector('.r-group-head .r-num').textContent}`).join(', '));
  const current = () => page.evaluate(() => document.querySelector('.r-row-item[aria-current="true"]')?.dataset.key ?? null);
  const watched = () => page.evaluate(() => window.fixture.live.watched);
  const focused = () => page.evaluate((selector) => document.activeElement?.matches(selector) === true, field);
  const all = () => text(page, '.r-nav [data-v="sessions"] .r-count');
  const calls = () => page.evaluate(() => JSON.stringify(window.fixture.live.calls));
  const connect = (...sessions) => page.evaluate((sessions) => { const f = window.fixture; for (const session of sessions) f.world.sessions.push({ ...f.world.sessions[0], firstMessage: '', busy: false, ...session }); f.live.emit(); }, sessions);
  const ops = { user: 'ops', cwd: '/srv/work', project: 'p-harbor', projectName: 'harbor' };
  await page.click('.r-nav [data-v="sessions"]'); await settle(page);
  const sent = await calls();
  // Six sessions are their own overview; the seventh brings the field.
  await connect({ key: 'route-5', id: 's-bill', name: 'billing-export', started: Date.UTC(2026, 0, 15, 13, 50) }, { ...ops, key: 'route-6', id: 's-bench', name: 'parser-bench', host: 'wren' }); await settle(page);
  check(await page.locator(field).count() === 0 && await all() === '6', 'six sessions are listed without a filter');
  await page.focus('.r-row-item[data-key="route-4"]');
  await connect({ ...ops, key: 'route-7', id: 's-deploy', name: 'deploy-check', host: 'heron' }); await settle(page);
  check(await page.locator(field).isVisible() && await rows() === 'route-7 route-5 route-1 route-3 route-2 route-6 route-4' && await current() === 'route-1', `seven have one above them: ${await rows()}`);
  check(await page.evaluate(() => document.activeElement?.matches('.r-row-item[data-key="route-4"]') === true), 'the list under the field that came is the list it was: the keyboard is still at its row');
  await page.keyboard.press('/'); await settle(page);
  check(await focused() && await page.inputValue(field) === '', 'the slash leads to the field and is not typed into it');
  // From a row in the middle of the list, where either key would have a row to go to if it were taken as a key.
  await page.click('.r-pane-list .r-row-item[data-key="route-3"]'); await settle(page);
  await page.keyboard.press('/'); await settle(page);
  for (const letter of ['j', 'k']) {
    await page.keyboard.type(letter); await settle(page);
    check(await page.inputValue(field) === letter && await watched() === 'route-3', `a ${letter} typed into the field is text, and the open session is the one it was: ${await watched()}`);
    await page.keyboard.press('Backspace'); await settle(page);
  }
  await page.click('.r-pane-list .r-row-item[data-key="route-1"]'); await settle(page);
  await page.keyboard.press('/'); await settle(page);
  // A word of the project name, in other letters: the sessions of that project, their group with its smaller count, no other group.
  await page.keyboard.type('TIDEPOOL'); await settle(page);
  check(await rows() === 'route-5 route-1 route-2' && await groups() === 'mira@kestrel 3', `the list is narrowed, and its groups with it: ${await rows()}; ${await groups()}`);
  check(await all() === '7', 'the count of all sessions is not narrowed');
  await page.keyboard.type(' notes'); await settle(page);
  check(await rows() === 'route-2' && await groups() === 'mira@kestrel 1', `a second word narrows further: ${await rows()}`);
  check(await current() === null && await text(page, '.r-s-title') === 'csv-import' && await watched() === 'route-1', 'the open session stays open when its row is no longer listed');
  // Typed in the middle of the text while an unrelated snapshot arrives.
  await page.fill(field, 'wen'); await page.keyboard.press('ArrowLeft'); await page.keyboard.press('ArrowLeft');
  await page.evaluate(() => { const f = window.fixture; f.world.sessions[1].busy = true; f.live.emit(); }); await settle(page);
  await page.keyboard.type('r'); await settle(page);
  check(await page.inputValue(field) === 'wren' && await focused(), `text, focus and caret survive a snapshot: ${await page.inputValue(field)}`);
  check(await rows() === 'route-6 route-4' && await groups() === 'ops@wren 2', `a word of user@host: ${await rows()}`);
  // j and k know the rows that are listed. The open session is not one of them: either key opens the first.
  await page.click('.r-s-title');
  await page.keyboard.press('k'); await settle(page);
  check(await current() === 'route-6' && await watched() === 'route-6', `from a session that is not listed a key opens the first that is: ${await current()}`);
  await page.keyboard.press('j'); await page.keyboard.press('j'); await settle(page);
  check(await current() === 'route-4', 'j goes down and stops at the last one listed');
  await page.keyboard.press('k'); await page.keyboard.press('k'); await settle(page);
  check(await current() === 'route-6', `k goes up and stops at the first one listed, not at the session before it in the whole list: ${await current()}`);
  // Enter opens the first one listed, which is not the first of all.
  await page.keyboard.press('/'); await page.keyboard.type('tidepool'); await page.keyboard.press('Enter'); await settle(page);
  check(await rows() === 'route-5 route-1 route-2' && await current() === 'route-5' && await watched() === 'route-5', `Enter in the field opens the first session listed: ${await current()}`);
  // Beside the list the keyboard is then at that session's row: j moves on at once, and the slash leads back.
  check(await page.evaluate(() => document.activeElement?.matches('.r-row-item[data-key="route-5"]') === true), 'after Enter the keyboard is at the row of the session that opened');
  await page.keyboard.press('j'); await settle(page);
  check(await current() === 'route-1' && await watched() === 'route-1' && await page.inputValue(field) === 'tidepool' && await rows() === 'route-5 route-1 route-2', `j then opens the next one listed, and the filter is as it was: ${await current()}`);
  await page.keyboard.press('/'); await settle(page);
  check(await focused() && await page.evaluate((selector) => { const input = document.querySelector(selector); return input.selectionStart === 0 && input.selectionEnd === input.value.length; }, field) && await page.inputValue(field) === 'tidepool', 'the slash leads back to the field, with its text selected');
  // A key of an input method's composition is neither.
  await page.fill(field, 'wren');
  await page.evaluate((selector) => { const input = document.querySelector(selector); for (const key of ['Enter', 'Escape']) for (const init of [{ isComposing: true }, { keyCode: 229 }]) input.dispatchEvent(new KeyboardEvent('keydown', { key, bubbles: true, cancelable: true, ...init })); }, field); await settle(page);
  check(await current() === null && await watched() === 'route-1' && await page.inputValue(field) === 'wren' && await focused(), 'a key of an input method neither opens a session nor empties the field');
  // j too, from a session that is not listed, opens the first that is.
  await page.click('.r-s-title'); await page.keyboard.press('j'); await settle(page);
  check(await current() === 'route-6' && await watched() === 'route-6', `from a session that is not listed j opens the first that is: ${await current()}`);
  await page.keyboard.press('/');
  await page.keyboard.press('Escape'); await settle(page);
  check(await page.inputValue(field) === '' && await focused() && (await rows()).split(' ').length === 7, 'Escape empties a field that holds text and stays in it');
  await page.keyboard.press('Escape'); await settle(page);
  check(!(await focused()) && await page.locator(field).isVisible(), 'Escape in an empty field gives the focus up');
  // The slash closes an open menu: Escape in the empty field then gives the focus up, and the next key is not typed.
  await page.click('.r-user-button'); await settle(page);
  check(await page.locator('.r-menu').isVisible(), 'the menu is open');
  await page.keyboard.press('/'); await settle(page);
  check(await focused() && await page.locator('.r-menu').count() === 0, 'the slash leads to the field and closes the menu');
  await page.keyboard.press('Escape'); await page.keyboard.press('j'); await settle(page);
  check(!(await focused()) && await page.inputValue(field) === '' && await current() === 'route-4', `Escape then gives the focus up, and j moves through the list: ${await current()}`);
  const open = await text(page, '.r-s-title');
  // Nothing matches: said instead of the rows, with the way back.
  await page.keyboard.press('/'); await page.keyboard.type('no such session'); await settle(page);
  check(await rows() === '' && await page.locator('.r-pane-list section').count() === 0 && await page.locator(clear).isVisible() && await text(page, '.r-s-title') === open, 'no rows and no groups, and the open session is still open');
  await page.click(clear); await settle(page);
  check(await page.inputValue(field) === '' && await focused() && (await rows()).split(' ').length === 7 && await page.locator(clear).count() === 0, 'the button empties the field and leaves the keyboard in it');
  // The text is the page's for as long as it lives: a look elsewhere does not lose it.
  await page.keyboard.type('wren');
  await page.click('.r-nav [data-v="inbox"]'); await page.click('.r-nav [data-v="sessions"]'); await settle(page);
  check(await page.inputValue(field) === 'wren' && await rows() === 'route-6 route-4', 'the filter is as it was after a look at the inbox');

  // A narrow screen has the same field above its list, as wide as the list.
  await page.setViewportSize({ width: 390, height: 844 }); await settle(page);
  await page.click('.r-s-head .r-back'); await settle(page);
  const [left, right, heading] = await page.evaluate((selector) => { const edges = (found) => document.querySelector(found).getBoundingClientRect(), input = edges(selector), list = edges('.r-pane-list'); return [input.left - list.left, list.right - input.right, edges('.r-group-head strong').left - list.left]; }, field);
  check(await page.locator(field).isVisible() && left === right && left === heading, `the field spans the list as its headings do: ${left} px before it, ${right} px after it, a heading begins at ${heading} px`);
  await page.click('.r-row-item[data-key="route-4"]'); await settle(page);
  check(await page.locator('.r-s-title').isVisible() && !(await page.locator(field).isVisible()), 'a session opens over the narrowed list');
  await page.click('.r-s-head .r-back'); await settle(page);
  check(await page.inputValue(field) === 'wren' && await rows() === 'route-6 route-4', 'and the list is still narrowed on the way back');
  // Not every engine takes the keyboard from a field that is hidden; this one does, but only when it next draws.
  await page.focus(field);
  const released = await page.evaluate((selector) => { const input = document.querySelector(selector); input.dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter', bubbles: true, cancelable: true })); return document.activeElement !== input; }, field); await settle(page);
  check(await page.locator('.r-s-title').isVisible() && await watched() === 'route-6', `Enter opens the first session listed over the list there: ${await watched()}`);
  check(released, 'and the keyboard is not left in a field that is out of sight');
  // The list scrolls under the field.
  await page.click('.r-s-head .r-back'); await page.fill(field, ''); await page.setViewportSize({ width: 390, height: 420 }); await settle(page);
  const top = () => page.evaluate((selector) => document.querySelector(selector).getBoundingClientRect().top, field);
  const above = await top();
  const scrolled = await page.evaluate(() => { const pane = document.querySelector('.r-pane-list .r-pane'); pane.scrollTop = pane.scrollHeight; return pane.scrollTop; });
  check(scrolled > 0 && await top() === above && await page.locator(field).isVisible(), 'the field stays where it is while the list scrolls');
  await page.setViewportSize({ width: 1280, height: 800 }); await settle(page);

  // A field that holds text stays when fewer sessions are left; emptied then, it goes.
  await page.fill(field, 'wren');
  await page.evaluate(() => { const f = window.fixture; f.world.sessions = f.world.sessions.filter((session) => session.key !== 'route-7'); f.live.emit(); }); await settle(page);
  check(await all() === '6' && await page.inputValue(field) === 'wren' && await rows() === 'route-6 route-4', 'with six sessions a filter that holds text is still there');
  await page.keyboard.press('Escape'); await settle(page);
  check(await page.locator(field).count() === 0 && (await rows()).split(' ').length === 6, 'and is gone once it is empty');
  check(await calls() === sent, `the filter sent nothing: ${await calls()}`);
});

await scenario('a screen that turns wide under a filter opens the first session that is listed', 390, 844, async (page, check) => {
  await page.evaluate(() => { const f = window.fixture; for (const key of ['route-5', 'route-6', 'route-7']) f.world.sessions.push({ ...f.world.sessions[0], key, name: key }); f.live.emit(); });
  await page.click('.r-tabbar [data-v="sessions"]'); await settle(page);
  await page.fill('input[data-draft="filter"]', 'wren'); await settle(page);
  await page.setViewportSize({ width: 1280, height: 800 }); await settle(page);
  const open = await page.evaluate(() => [document.querySelector('.r-row-item[aria-current="true"]')?.dataset.key ?? null, window.fixture.live.watched]);
  check(open[0] === 'route-4' && open[1] === 'route-4', `the session beside a narrowed list is one of that list: ${open}`);
});

await scenario('nothing connected: a view says how to connect and opens the pairing steps; sessions that connect then are shown', 1280, 800, async (page, check) => {
  const held = await page.evaluate(() => { const f = window.fixture, held = { sessions: f.world.sessions, items: f.world.items }; f.world.sessions = []; f.world.items = []; f.live.emit(); return held; });
  await settle(page);
  const pair = '.r-pane-list .r-empty [data-act="nav"][data-v="hosts"]';
  check(await page.locator(pair).isVisible(), 'the inbox offers to pair a host');
  await page.click('.r-nav [data-v="sessions"]'); await settle(page);
  check(await page.locator('.r-pane-detail *').count() === 0, 'no session is open');
  await page.click(pair); await settle(page);
  check(await page.locator('.r-stepper').isVisible(), 'its button opens Hosts with the pairing steps');
  await page.click('.r-nav [data-v="sessions"]');
  await page.evaluate((held) => { const f = window.fixture; f.world.sessions = held.sessions; f.world.items = held.items; f.live.emit(); }, held); await settle(page);
  check(await page.locator('.r-row-item[aria-current="true"]').count() === 1 && await page.evaluate(() => window.fixture.live.watched) !== null, 'when sessions connect, the first is opened beside the list and read');
});

for (const [width, height] of [[1280, 800], [390, 844]]) await scenario(`an answer under way at ${width}: it is seen with the item and in the list, nothing of it is changed or sent again, and its end is said wherever the person is`, width, height, async (page, check) => {
  const row = (id) => `.r-row-item[data-key="p-tide/${id}"]`, narrow = width === 390, failure = page.locator('.r-toast[data-failed="true"]');
  const updates = () => page.evaluate(() => JSON.stringify(window.fixture.live.calls.filter((call) => call.call === 'update').map((call) => [call.key, call.text])));
  const under = (selector) => page.locator(`${selector} .r-spin`).count();
  // Answers with the first option; Pi's reply is held, and is what `problem` says when it comes.
  const answer = async (id, problem) => {
    if (await page.locator(row(id)).isVisible()) await page.click(row(id));
    await settle(page); await page.click('.r-opt >> nth=0');
    await page.evaluate((problem) => { const { live } = window.fixture; if (problem !== null) live.failNext('update', problem); live.hold(); }, problem);
    await page.click(primary); await settle(page);
    return page.inputValue(draft);
  };
  const reply = async () => { await page.evaluate(() => window.fixture.live.release()); await settle(page); };

  const text41 = await answer('Q41', null), button = page.locator('.r-composer [data-act="send"]').first();
  check(await under(row('Q41')) === 1 && await under('.r-pane-list') === 1 && await under('.r-d-kicker') === 1 && await under('.r-composer') === 1, 'the item says so in the list, in its heading and on its button; no other item does');
  check(await button.isDisabled() && await button.evaluate((node) => getComputedStyle(node).opacity) === '1', 'the button cannot be used, and is not faded as one that has nothing to do');
  await page.locator('.r-opt').nth(1).click({ force: true }); await button.click({ force: true });
  await page.focus(draft); await page.keyboard.type(' and more'); await page.keyboard.press('Control+Enter');
  await page.click('.r-d-title'); await page.keyboard.press('2'); await settle(page);
  check(await updates() === JSON.stringify([['p-tide/Q41', text41]]) && await page.inputValue(draft) === text41, `sent once, and what stands there is what was sent: ${await page.inputValue(draft)}`);
  await reply();
  check(await page.locator('.r-app .r-spin').count() === 0 && await text(page, '.r-d-kicker .r-tag') === 'OA12', 'saved: nothing is under way, and the next item is open');

  // Refused after the person went on to something else: said over the page, with the way back to the item.
  if (narrow) await page.click('.r-detail-bar .r-back');
  const text39 = await answer('Q39', 'offline');
  await page.click(narrow ? '.r-detail-bar .r-back' : row('A19')); await settle(page);
  check(await under(row('Q39')) === 1 && await failure.count() === 0, 'the list still says what is under way');
  await reply();
  check(await under('.r-pane-list') === 0 && (await failure.innerText()).includes('Q39'), 'what was not saved is said over the page');
  await failure.locator('[data-act="open-item"]').click(); await settle(page);
  check(await text(page, '.r-d-kicker .r-tag') === 'Q39' && await page.inputValue(draft) === text39 && await page.locator('.r-composer [role="alert"]').isVisible() && await page.locator(primary).isEnabled(), 'which leads back to the item, its text and what went wrong');
  // With the item on screen it is said there, and not twice.
  await answer('Q39', 'offline'); await reply();
  check(await page.locator('.r-composer [role="alert"]').isVisible() && await failure.count() === 0, 'with the item on screen it is said with the item only');
  await page.click('.r-opt >> nth=1'); check(await page.inputValue(draft) !== text39, 'and another answer can be chosen again');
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
  check(await page.locator('[data-act="prompt"]').count() === 0 && await page.locator('textarea[data-draft="session"]').count() === 0 && await page.locator('.r-composer-off').isVisible(), 'prompts off is said, and nothing can be written or submitted');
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
  return line === null ? null : line.getBoundingClientRect()[edge] - pane.getBoundingClientRect().top;
}, [key, edge]);
// A place is kept when it is the same to less than a pixel: a pane scrolls by whole pixels, its entries are not that tall.
const kept = (now, then) => now !== null && then !== null && Math.abs(now - then) < 1;
const px = (value) => (value === null ? 'gone' : value.toFixed(2));
const firstShown = (page) => page.evaluate(() => {
  const pane = document.querySelector('[data-tail]'), edge = pane.getBoundingClientRect().top;
  return [...pane.querySelectorAll('.r-line')].find((line) => line.getBoundingClientRect().top >= edge).dataset.key;
});
const openSession = async (page, name) => { await page.click('.r-nav [data-v="sessions"]'); await page.click(`.r-row-item:has-text("${name}")`); await settle(page); };

await scenario('a session shows its recent messages: newest at the end, what is read in passing as one line that opens, and the reader is not moved while reading back', 1280, 800, async (page, check) => {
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

  // A prompt and a reply are there whole. A thought, a call, its output and a note are one line each until opened.
  const whole = (kind) => page.locator(`.r-line-${kind} .r-line-text`).count();
  check(await whole('user') === 1 && await whole('assistant') === 2 && await page.locator('.r-line-aside .r-line-text').count() === 0, 'a prompt and a reply are shown whole, everything else closed');
  const output = page.locator('.r-line-output', { hasText: 'const row0' }), row = output.locator('.r-line-row'), key = await output.getAttribute('data-key');
  check(await row.getAttribute('aria-expanded') === 'false' && (await output.innerText()).includes('const row0') && !(await output.innerText()).includes('const row1 ='), 'a closed entry shows its first line and no more');
  // Opened by a reader who is at the end, where new messages would otherwise keep the pane.
  const before = await pane(page), top = await where(page, key);
  await row.evaluate((button) => button.click()); await settle(page);
  check(await row.getAttribute('aria-expanded') === 'true' && (await output.locator('.r-line-text').innerText()).includes('const row13 ='), 'all of it is shown on request');
  check(before.toEnd <= 1 && (await pane(page)).top === before.top && kept(await where(page, key), top), 'opening does not move the reader');
  // What says nothing more than its heading has nothing to open.
  await say(page, 'route-1', '', 'noop'); await say(page, 'route-1', ' \n\n', 'blank'); await settle(page);
  check(await page.locator('.r-line-output', { hasText: 'noop' }).locator('button').count() === 0 && await page.locator('.r-line-output', { hasText: 'blank' }).locator('button').count() === 0, 'an entry without text, or of blank lines only, is not a button');

  await page.evaluate(() => { const p = document.querySelector('[data-tail]'); p.scrollTop = p.scrollHeight; });
  await say(page, 'route-1', 'A new message while the reader is at the end.'); await settle(page);
  check((await lines.last().innerText()).includes('A new message while') && (await pane(page)).toEnd <= 1, 'a reader at the end stays at the end');
  check(await row.getAttribute('aria-expanded') === 'true', 'what was opened stays open');
  await page.evaluate(() => { const f = window.fixture; f.world.connection = 'lost'; f.live.emit(); f.world.connection = 'live'; f.live.emit(); }); await settle(page);
  check(await row.getAttribute('aria-expanded') === 'true', 'also when this page reconnects and is sent the tail again');
  await page.evaluate(() => { document.querySelector('[data-tail]').scrollTop = 120; });
  await say(page, 'route-1', 'Another one while the reader reads back.'); await settle(page);
  check((await pane(page)).top === 120, 'a reader who scrolled back is left where they read');
  // It is a button: the keyboard closes it again.
  await row.focus(); await page.keyboard.press('Enter'); await settle(page);
  check(await row.getAttribute('aria-expanded') === 'false' && await output.locator('.r-line-text').count() === 0, 'and it closes again, from the keyboard too');
  // What was opened in one session is not open in another, nor on return.
  await row.evaluate((button) => button.click()); await settle(page);
  await page.click('.r-row-item[data-key="route-2"]'); await page.click('.r-row-item[data-key="route-1"]'); await settle(page);
  check(await page.locator('.r-line-aside[data-open]').count() === 0, 'a session is opened with everything closed');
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
  check(await watched() === null, 'nothing is asked for while no session is on screen');
  await page.click('.r-nav [data-v="sessions"]'); await settle(page);
  check(await watched() === 'route-1', 'the session that opens beside the list is asked for');
  await page.click('.r-row-item:has-text("release-notes")'); await settle(page);
  check(await watched() === 'route-2', 'the open session is asked for');
  await explained('a session that sent nothing');
  await page.click('.r-row-item[data-key="route-4"]'); await settle(page);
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
  check(kept(await where(page, key), at), `the entry being read stays where it was (${px(at)} → ${px(await where(page, key))})`);
  check(selected !== '' && await page.evaluate(() => window.getSelection().toString()) === selected, 'a selected text stays selected');
  // Nor does it creep: every arrival moves the pane by a whole number of pixels for entries that are not that tall.
  for (let n = 0; n < 40; n++) await say(page, 'route-1', `Arrival ${n} of many.`);
  await settle(page);
  check(kept(await where(page, key), at), `after many more arrivals it is still there (${px(at)} → ${px(await where(page, key))})`);
  // This page's own connection drops and returns: the reader is where they were at each step, and so is a text
  // being typed. Then at the end: still at the end.
  const lose = (state) => page.evaluate((state) => { const f = window.fixture; f.world.connection = state; f.live.emit(); }, state);
  await page.focus('textarea[data-draft="session"]'); await page.keyboard.type('half a');
  for (const state of ['lost', 'live']) {
    await lose(state); await settle(page);
    check(kept(await where(page, key), at), `the entry being read stays where it was when the connection is ${state} (${px(at)} → ${px(await where(page, key))})`);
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
  check(kept(await where(page, near), nearAt), `a reader near the end is not pushed back by a change elsewhere (${px(nearAt)} → ${px(await where(page, near))})`);
});

await scenario('a text taller than the screen: opening keeps its heading in place, the heading stays in sight while it is read, and closing it there leaves the reader at it', 1280, 800, async (page, check) => {
  await openSession(page, 'csv-import');
  for (let n = 0; n < 40; n++) await say(page, 'route-1', `Message ${n} before the long output.`);
  await say(page, 'route-1', tall(80), 'make');
  for (let n = 0; n < 40; n++) await say(page, 'route-1', `Message ${n} after the long output.`);
  await settle(page);
  const long = page.locator('.r-line-output', { hasText: 'output line 0' }), key = await long.getAttribute('data-key'), row = long.locator('.r-line-row');
  // Where the heading of the entry is shown in the pane, which is not where the entry begins once it sticks.
  const heading = () => row.evaluate((button) => button.getBoundingClientRect().top - document.querySelector('[data-tail]').getBoundingClientRect().top);
  // The clicks are the page's own: a driver that scrolls its target into view first would move the reader itself.
  await long.evaluate((line) => line.scrollIntoView({ block: 'center' }));
  const top = await where(page, key);
  await row.evaluate((button) => button.click()); await settle(page);
  check(await row.getAttribute('aria-expanded') === 'true' && kept(await where(page, key), top), `opening keeps the entry where it was (${px(top)} → ${px(await where(page, key))})`);
  check(await long.evaluate((line) => line.getBoundingClientRect().height > document.querySelector('[data-tail]').clientHeight), 'the text is taller than the pane');
  // Read on into the middle of it: the entry began far above, its heading is still at the top of the pane.
  await page.evaluate(() => { const p = document.querySelector('[data-tail]'); p.scrollTop += p.clientHeight; }); await settle(page);
  check(await where(page, key) < -100 && kept(await heading(), 0), `the heading stays in sight while the text is read (entry at ${px(await where(page, key))}, heading at ${px(await heading())})`);
  check(await page.evaluate(() => { const p = document.querySelector('[data-tail]').getBoundingClientRect(), found = document.elementFromPoint(p.left + 80, p.top + 8); return found?.closest('.r-line-row')?.getAttribute('aria-expanded'); }) === 'true', 'and is what a click there reaches');
  await row.evaluate((button) => button.click()); await settle(page);
  check(await row.getAttribute('aria-expanded') === 'false' && kept(await where(page, key), 0), `closed from there, the entry is where its heading was (${px(await where(page, key))})`);
  // An entry whose heading is partly above the pane opens with its beginning in sight.
  await page.evaluate(() => { document.querySelector('[data-tail]').scrollTop += 10; });
  check(kept(await where(page, key), -10), 'the heading is cut by the top of the pane');
  await row.evaluate((button) => button.click()); await settle(page);
  check(kept(await where(page, key), 0), `opened, it begins at the top of the pane (${px(await where(page, key))})`);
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
  await page.click('.r-tabbar [data-v="sessions"]'); await settle(page);
  check(await page.locator('.r-row-item[aria-current="true"]').count() === 0 && await page.evaluate(() => window.fixture.live.watched) === null, 'a narrow screen shows the list alone: no session is opened or read before one is chosen');
  await page.click('.r-row-item:has-text("csv-import")'); await settle(page);
  await page.click('.r-s-head .r-back'); await settle(page);
  check(!(await page.locator('.r-line').first().isVisible()), 'the list covers the session on a narrow screen');
  // What arrives meanwhile is laid out without a box: nothing can be scrolled until the pane shows.
  for (let n = 0; n < 30; n++) await say(page, 'route-1', `Message ${n} that arrived behind the list.`);
  await settle(page);
  await page.setViewportSize({ width: 844, height: 390 }); await settle(page);
  check(await page.locator('.r-line').last().isVisible() && await page.locator('.r-row-item:has-text("csv-import")').isVisible(), 'side by side, the session has its messages');
  const room = await page.evaluate(() => { const p = document.querySelector('[data-tail]'), box = p.getBoundingClientRect(), composer = p.querySelector('.r-composer').getBoundingClientRect(); return Math.round(composer.top - box.top); });
  check((await pane(page)).toEnd <= 1 && room >= 60, `when it comes into view it stands at its newest message, with room to read it on a low screen (${room}px)`);
});

// Notifications: the browser's side is the fixture's `desk`.
const bell = '.r-menu [data-act="notify"]';
const bellState = (page) => page.getAttribute(bell, 'data-v');
const desk = (page) => page.evaluate(() => { const { shown, asked, raised, chosen, front } = window.fixture.desk; return { shown: shown.map(({ tag, title, body, open }) => ({ tag, title, body, open })), open: shown.filter((note) => note.open).map((note) => note.tag), asked, raised, chosen, front }; });
const background = (page) => page.evaluate(() => { window.fixture.desk.front = false; });
/** Items that the next snapshot lists: [id, kind, status, title] each, in the project tidepool. */
const arrive = async (page, ...items) => {
  await page.evaluate((items) => { const f = window.fixture; for (const [id, kind, status, title] of items) f.world.items.push({ ...f.world.items[0], activity: [], key: `p-tide/${id}`, id, kind, status, title }); f.live.emit(); }, items);
  await settle(page);
};
const turn = async (page, id, status) => {
  await page.evaluate(([id, status]) => { const f = window.fixture, item = f.world.items.find((candidate) => candidate.id === id); item.status = status; item.rev += 1; f.live.emit(); }, [id, status]);
  await settle(page);
};
/** A click on the row where it does nothing: it says so to assistive software, and a person can still click it. */
const press = (page) => page.click(bell, { force: true });
/** The person turns notifications on and lets the browser show them. The menu stays open. */
const allow = async (page) => { await page.click('.r-user-button'); await page.click(bell); await page.evaluate(() => window.fixture.desk.decide('granted')); await settle(page); };

await scenario('notifications are off until the person turns them on: nothing is asked or shown, the browser is asked once, and refused it shows nothing', 1280, 800, async (page, check) => {
  await background(page); await arrive(page, ['Q50', 'q', 'pending', 'Asked while off']);
  let seen = await desk(page);
  check(seen.asked === 0 && seen.shown.length === 0 && !seen.chosen, 'off by default: nothing is asked, nothing is shown');
  await page.click('.r-user-button');
  check(await bellState(page) === 'off' && await page.getAttribute(bell, 'aria-checked') === 'false', `the row says off: ${await bellState(page)}`);
  await page.click(bell); await page.click(bell); await settle(page);
  seen = await desk(page);
  check(seen.asked === 1, `the browser is asked once while its prompt is open: ${seen.asked}`);
  check(await page.locator(bell).isVisible() && await bellState(page) === 'off' && !seen.chosen, 'the menu stays open, and nothing is on before the browser permits it');
  await page.evaluate(() => window.fixture.desk.decide('denied')); await settle(page);
  check(await bellState(page) === 'blocked' && await page.getAttribute(bell, 'aria-disabled') === 'true', `refused: ${await bellState(page)}`);
  await press(page); await arrive(page, ['Q51', 'q', 'pending', 'Asked while blocked']);
  seen = await desk(page);
  check(seen.asked === 1 && seen.shown.length === 0 && !seen.chosen && await page.locator(bell).isVisible(), 'a blocked row does nothing, and nothing is shown');
  // The person left the prompt without an answer: still off, and the next click asks again.
  await page.evaluate(() => { const f = window.fixture; f.desk.permission = 'default'; f.live.emit(); }); await settle(page);
  await page.click(bell); await page.evaluate(() => window.fixture.desk.decide('default')); await settle(page);
  check(await bellState(page) === 'off' && !(await desk(page)).chosen, 'a prompt left unanswered turns nothing on');
  await page.click(bell);
  check((await desk(page)).asked === 3, 'and the browser can be asked again');
});

await scenario('notifications on: the choice outlives the page; in the background an item that begins to wait is told once, by its key, project, id and title as text; in front nothing is', 1280, 800, async (page, check) => {
  await allow(page);
  check(await bellState(page) === 'on' && await page.getAttribute(bell, 'aria-checked') === 'true' && await page.getAttribute(bell, 'aria-disabled') === null, `granted: ${await bellState(page)}`);
  check((await desk(page)).asked === 1 && await page.locator(bell).isVisible(), 'asked once, and the menu stays open');
  await page.evaluate(() => window.fixture.remount()); await page.waitForSelector('.r-row-item'); await settle(page);
  await page.click('.r-user-button');
  check(await bellState(page) === 'on', `a page mounted again in this browser is still on: ${await bellState(page)}`);
  await arrive(page, ['Q50', 'q', 'pending', 'Arrived in front']);
  check((await desk(page)).shown.length === 0, 'in front nothing is shown: the page shows the item itself');
  await background(page);
  const title = '<img src=x onerror="window.__xss=1"> & <b>keep</b> one row?';
  await arrive(page, ['Q51', 'q', 'pending', title]);
  let seen = await desk(page);
  check(seen.shown.length === 1, `one notification, and none for what waited before or arrived in front: ${seen.shown.map((note) => note.tag).join(' ')}`);
  check(seen.shown[0].tag === 'p-tide/Q51' && seen.shown[0].title === 'Reins · tidepool' && seen.shown[0].body === `Q51 ${title}`, `tag, title and body: ${JSON.stringify(seen.shown[0])}`);
  check(await page.evaluate(() => window.__xss === undefined), 'the title is text');
  await turn(page, 'Q51', 'blocked'); await turn(page, 'Q41', 'blocked');
  check((await desk(page)).shown.length === 1, 'an item that goes on waiting is not told again');
  // The person's own question: told when its answer arrives, not when it is asked.
  await arrive(page, ['A52', 'a', 'asked', 'Which parser is faster?']);
  check((await desk(page)).shown.length === 1, 'a question to the model does not wait for the person');
  await turn(page, 'A52', 'unread');
  seen = await desk(page);
  check(seen.shown.length === 2 && seen.shown[1].tag === 'p-tide/A52' && seen.shown[1].body === 'A52 answered: Which parser is faster?', `the answer is told: ${JSON.stringify(seen.shown[1])}`);
  await arrive(page, ['OA53', 'oa', 'pending', 'Restart the staging worker']);
  seen = await desk(page);
  check(seen.shown.length === 3 && seen.shown[2].body === 'OA53 Restart the staging worker' && seen.open.length === 3, 'an operator action is told, and each stays until something closes it');
  // The connection is lost and comes back with the same lists: nothing is told again, nothing is closed.
  await page.evaluate(() => { const f = window.fixture; f.world.connection = 'lost'; f.live.emit(); f.world.connection = 'live'; f.live.emit(); }); await settle(page);
  seen = await desk(page);
  check(seen.shown.length === 3 && seen.open.length === 3, 'a reconnection tells nothing again');
});

await scenario('a click on the row of the notifications does what the row says, or nothing: a row that the browser has left behind is shown anew, and the next click acts', 1280, 800, async (page, check) => {
  await allow(page);
  check(await bellState(page) === 'on', 'the row says on');
  // The permission is reset to "ask" in the browser's settings while the menu is open: nothing renders.
  await page.evaluate(() => { window.fixture.desk.permission = 'default'; });
  check(await bellState(page) === 'on', 'the row still says on');
  await page.click(bell); await settle(page);
  let seen = await desk(page);
  check(seen.asked === 1, `a click meant to turn them off does not ask the browser: ${seen.asked} prompts`);
  check(seen.chosen && await page.locator(bell).isVisible() && await bellState(page) === 'off', `the choice is unchanged, and the row says what is the case now: ${await bellState(page)}`);
  await page.click(bell); await settle(page);
  seen = await desk(page);
  check(seen.asked === 2, `the next click acts on what is seen, and asks: ${seen.asked} prompts`);
  await page.evaluate(() => window.fixture.desk.decide('granted')); await settle(page);
  check(await bellState(page) === 'on', 'granted, they are on again');
});

await scenario('a project that connects while the page is open brings what waits in it as known: nothing is told of it, and what begins to wait there afterwards is', 1280, 800, async (page, check) => {
  await allow(page);
  await background(page);
  // The person starts Pi in another project, whose inbox holds two items from earlier.
  const lists = (ids) => page.evaluate((ids) => {
    const f = window.fixture;
    if (!f.world.sessions.some((session) => session.project === 'p-reef')) f.world.sessions.push({ ...f.world.sessions[0], key: 'route-9', id: 's-reef', name: 'reef', project: 'p-reef', projectName: 'reef' });
    for (const id of ids) f.world.items.push({ ...f.world.items[0], activity: [], key: `p-reef/${id}`, project: 'p-reef', projectName: 'reef', session: 's-reef', id, title: `Question ${id}` });
    f.live.emit();
  }, ids);
  await lists(['Q1', 'Q2']); await settle(page);
  check(await page.locator('[data-key="p-reef/Q1"] >> button').first().isVisible(), 'the items of the new project are listed');
  check((await desk(page)).shown.length === 0, `what waited in a project before it connected is not told: ${(await desk(page)).shown.map((note) => note.tag).join(' ')}`);
  await lists(['Q3']); await settle(page);
  const seen = await desk(page);
  check(seen.shown.length === 1 && seen.shown[0].tag === 'p-reef/Q3' && seen.shown[0].title === 'Reins · reef', `what begins to wait there afterwards is told: ${JSON.stringify(seen.shown)}`);
});

await scenario('a click on a notification brings the page to the front with its item open and closes it; an item answered elsewhere, turning off and the end of the page close theirs', 390, 844, async (page, check) => {
  await allow(page);
  await page.click('.r-tabbar [data-v="sessions"]'); await page.click('.r-row-item:has-text("csv-import")'); await settle(page);
  await background(page);
  await arrive(page, ['Q60', 'q', 'pending', 'First'], ['OA61', 'oa', 'pending', 'Second'], ['Q62', 'q', 'pending', 'Third']);
  check((await desk(page)).open.length === 3, 'three that begin to wait together are told one by one');
  const reads = () => page.evaluate(() => window.fixture.live.calls.filter((call) => call.call === 'read' && call.key === 'p-tide/Q60').length);
  check(await reads() === 0, 'the item was not read before');
  await page.evaluate(() => window.fixture.desk.click('p-tide/Q60')); await settle(page);
  let seen = await desk(page);
  check(seen.raised === 1 && seen.front, 'the page is brought to the front');
  check(await text(page, '.r-d-kicker .r-tag') === 'Q60' && await page.locator('.r-d-title').isVisible() && await reads() === 1, 'the item is open and read, as from its row in the list');
  check(seen.open.join(' ') === 'p-tide/OA61 p-tide/Q62', `the clicked notification is closed, the others stay: ${seen.open.join(' ')}`);
  await turn(page, 'OA61', 'done');
  check((await desk(page)).open.join(' ') === 'p-tide/Q62', 'an item that was dealt with elsewhere takes its notification back');
  // Its project leaves: the item still waits there. A click then shows the list.
  await page.evaluate(() => { const f = window.fixture; f.world.items = f.world.items.filter((item) => item.id !== 'Q62'); f.live.emit(); }); await settle(page);
  check((await desk(page)).open.join(' ') === 'p-tide/Q62', 'an item that is merely not listed keeps its notification');
  await background(page);
  await page.evaluate(() => window.fixture.desk.click('p-tide/Q62')); await settle(page);
  seen = await desk(page);
  check(seen.raised === 2 && seen.open.length === 0, 'a click on it brings the page to the front and closes it');
  check(await page.locator('.r-tabbar [data-v="inbox"][aria-current="page"]').count() === 1 && await page.locator('[data-key="p-tide/Q41"] >> button').first().isVisible() && !(await page.locator('.r-d-title').isVisible()), 'the Inbox list is shown for an item that is no longer listed');
  await background(page);
  await arrive(page, ['Q63', 'q', 'pending', 'Fourth'], ['Q64', 'q', 'pending', 'Fifth']);
  check((await desk(page)).open.length === 2, 'two more are open');
  await page.click('.r-user-button'); await page.click(bell); await settle(page);
  seen = await desk(page);
  check(await bellState(page) === 'off' && !seen.chosen && seen.open.length === 0, `turning off closes all that are open: ${seen.open.join(' ')}`);
  await arrive(page, ['Q65', 'q', 'pending', 'Sixth']);
  check((await desk(page)).shown.length === 5, 'and nothing more is shown');
  await page.click(bell); await settle(page);
  check(await bellState(page) === 'on' && (await desk(page)).asked === 1, 'on again without a second prompt: the browser still permits it');
  await arrive(page, ['Q66', 'q', 'pending', 'Seventh']);
  check((await desk(page)).open.join(' ') === 'p-tide/Q66', 'what begins to wait then is told');
  await page.evaluate(() => window.fixture.app.dispose());
  check((await desk(page)).open.length === 0, 'the page that goes takes its notifications with it');
});

/** The address as it reads, whatever the page escaped in it, and the number of entries of the browser's history. */
const addressRead = (page) => page.evaluate(() => decodeURIComponent(window.location.hash));
const steps = (page) => page.evaluate(() => window.history.length);
const clickNote = async (page, tag) => { await page.evaluate((tag) => window.fixture.desk.click(tag), tag); await settle(page); };

await scenario("a click on a notification is the person's choice: the address is the item's in a new entry of the history, and Back shows what was open", 1280, 800, async (page, check) => {
  await allow(page);
  await page.click('.r-nav [data-v="sessions"]'); await page.click('.r-row-item[data-key="route-2"]'); await settle(page);
  const session = await addressRead(page), before = await steps(page);
  await background(page);
  await arrive(page, ['Q60', 'q', 'pending', 'First']);
  check(await addressRead(page) === session && await steps(page) === before, 'an item that begins to wait changes neither the address nor the history');
  await clickNote(page, 'p-tide/Q60');
  check(await text(page, '.r-d-kicker .r-tag') === 'Q60' && await addressRead(page) === '#/inbox/p-tide/Q60', `the item is open under its address: ${await addressRead(page)}`);
  check(await steps(page) === before + 1, `the history is one entry longer: ${await steps(page)} after ${before}`);
  await page.goBack(); await settle(page);
  check(await addressRead(page) === session && await text(page, '.r-s-title') === 'release-notes', `Back shows the session again: ${await addressRead(page)}`);
  // A notification that counts leads to the Inbox list in the same way.
  await background(page);
  await arrive(page, ...[70, 71, 72, 73].map((n) => [`Q${n}`, 'q', 'pending', `Question ${n}`]));
  await page.evaluate(() => { const f = window.fixture; f.world.items = f.world.items.filter((item) => item.id !== 'Q60'); f.live.emit(); }); await settle(page);
  await clickNote(page, (await desk(page)).open[0]);
  check((await addressRead(page)).startsWith('#/inbox') && await page.locator('.r-nav [data-v="inbox"][aria-current="page"]').count() === 1 && await steps(page) === before + 1, `the Inbox under its address, in a new entry: ${await addressRead(page)}`);
  await page.goBack(); await settle(page);
  check(await addressRead(page) === session && await text(page, '.r-s-title') === 'release-notes', `and Back shows the session: ${await addressRead(page)}`);
});

await scenario('a click on a notification while the account pages are shown leaves them through the address: the address becomes that of the item in a new entry of the history, and the item opens from it', 1280, 800, async (page, check) => {
  await allow(page);
  await page.click('.r-nav [data-v="sessions"]'); await page.click('.r-row-item[data-key="route-2"]'); await settle(page);
  await page.evaluate(() => { window.location.hash = '#account/tokens'; }); await settle(page);
  const before = await steps(page);
  await background(page);
  await arrive(page, ['Q60', 'q', 'pending', 'First']);
  await clickNote(page, 'p-tide/Q60');
  const seen = await desk(page);
  check(await addressRead(page) === '#/inbox/p-tide/Q60', `the address is the item's: ${await addressRead(page)}`);
  check(await steps(page) === before + 1, `the history is one entry longer: ${await steps(page)} after ${before}`);
  check(await text(page, '.r-d-kicker .r-tag') === 'Q60' && seen.raised === 1 && seen.open.length === 0, 'the item is open, the page in front, the notification closed');
  await page.goBack(); await settle(page);
  check(await addressRead(page) === '#account/tokens', `Back leads to the account page: ${await addressRead(page)}`);
  // An item that is no longer listed: the address of the Inbox, where a wide screen keeps the item beside the list.
  await background(page);
  await arrive(page, ['Q62', 'q', 'pending', 'Third']);
  await page.evaluate(() => { const f = window.fixture; f.world.items = f.world.items.filter((item) => item.id !== 'Q62'); f.live.emit(); }); await settle(page);
  await clickNote(page, 'p-tide/Q62');
  check((await addressRead(page)).startsWith('#/inbox') && await page.locator('.r-nav [data-v="inbox"][aria-current="page"]').count() === 1, `the Inbox for an item that is gone: ${await addressRead(page)}`);
});

await scenario("a click on a notification cancels a confirmation that is open and closes the person's menu; what was to be confirmed is not done", 1280, 900, async (page, check) => {
  await allow(page);
  await page.evaluate(() => { window.fixture.world.network = { state: 'online', url: 'https://node.example.test', failure: null, detail: null }; });
  await page.click('.r-nav [data-v="hosts"]'); await settle(page);
  await page.click('.r-user-button');
  await background(page);
  await arrive(page, ['Q60', 'q', 'pending', 'First'], ['Q61', 'q', 'pending', 'Second']);
  check(await page.locator('.r-menu').count() === 1, 'the menu is open');
  await clickNote(page, 'p-tide/Q60');
  check(await page.locator('.r-menu').count() === 0 && await text(page, '.r-d-kicker .r-tag') === 'Q60', 'the menu is closed and the item open');
  await page.click('.r-nav [data-v="hosts"]'); await settle(page);
  await page.click('[data-act="tn-disconnect"]');
  check(await page.locator('[role="alertdialog"]').count() === 1, 'the confirmation is open');
  await background(page);
  await clickNote(page, 'p-tide/Q61');
  check(await page.locator('[role="alertdialog"]').count() === 0, 'no dialog is on screen');
  check(await text(page, '.r-d-kicker .r-tag') === 'Q61', 'the item is open');
  check(await page.evaluate(() => window.fixture.live.calls.every((call) => !(call.call === 'network' && call.key === 'disconnect')) && window.fixture.world.network.state === 'online'), 'nothing was disconnected');
});

await scenario('many items that begin to wait at once are one notification that counts them; a click on it shows the Inbox', 390, 844, async (page, check) => {
  await allow(page);
  await page.click('.r-tabbar [data-v="hosts"]'); await settle(page);
  await background(page);
  await arrive(page, ...[70, 71, 72, 73, 74].map((n) => [`Q${n}`, 'q', 'pending', `Question ${n}`]));
  let seen = await desk(page);
  check(seen.shown.length === 1 && seen.shown[0].title === 'Reins' && /^5 /.test(seen.shown[0].body) && !seen.shown[0].tag.includes('/'), `one that counts five: ${JSON.stringify(seen.shown)}`);
  check(!seen.shown[0].body.includes('Question'), 'it carries no text of an item');
  await arrive(page, ...[75, 76, 77, 78].map((n) => [`Q${n}`, 'q', 'pending', `Question ${n}`]));
  seen = await desk(page);
  check(seen.open.length === 1 && /^9 /.test(seen.shown[1].body), `the next one takes its place and counts all nine: ${JSON.stringify(seen.shown[1])}`);
  await page.evaluate(() => window.fixture.desk.click(window.fixture.desk.shown[1].tag)); await settle(page);
  seen = await desk(page);
  check(seen.raised === 1 && seen.open.length === 0, 'a click brings the page to the front and closes it');
  check(await page.locator('.r-tabbar [data-v="inbox"][aria-current="page"]').count() === 1 && await page.locator('[data-key="p-tide/Q78"] >> button').first().isVisible(), 'the Inbox list is shown');
  // A count is taken back when none of its items waits any longer.
  await background(page);
  await arrive(page, ...[80, 81, 82, 83].map((n) => [`Q${n}`, 'q', 'pending', `Question ${n}`]));
  for (const n of [80, 81, 82]) await turn(page, `Q${n}`, 'answered');
  check((await desk(page)).open.length === 1, 'the count stays while one of its items waits');
  await turn(page, 'Q83', 'answered');
  check((await desk(page)).open.length === 0, 'and is closed with the last of them');
});

await scenario('a browser that cannot notify, or that took the permission back: the row says so, does nothing and fits a narrow screen', 320, 640, async (page, check) => {
  await page.evaluate(() => { window.fixture.desk.permission = 'unavailable'; });
  await page.click('.r-user-button');
  check(await bellState(page) === 'unavailable' && await page.getAttribute(bell, 'aria-disabled') === 'true', `not available: ${await bellState(page)}`);
  await press(page); await settle(page);
  let seen = await desk(page);
  check(seen.asked === 0 && !seen.chosen && await page.locator(bell).isVisible(), 'the row is inert, and the menu stays open');
  const fit = await page.evaluate(() => {
    const menu = document.querySelector('.r-menu').getBoundingClientRect(), row = document.querySelector('.r-menu [data-act="notify"]'), box = row.getBoundingClientRect(), state = row.querySelector('.r-menu-state');
    return { menu: [menu.left, menu.right], inside: menu.left >= 0 && menu.right <= innerWidth && state.getBoundingClientRect().right <= box.right, whole: state.scrollWidth <= state.clientWidth && state.getClientRects().length === 1, same: box.height === document.querySelector('.r-menu [data-act="theme"]').getBoundingClientRect().height };
  });
  check(fit.inside && fit.whole && fit.same, `the longest state is whole, inside the menu and the screen, on a row like the others: ${JSON.stringify(fit)}`);
  // Chosen and permitted once, then blocked in the browser's settings: the row says so and nothing is shown.
  await page.evaluate(() => { const desk = window.fixture.desk; desk.chosen = true; desk.permission = 'denied'; desk.front = false; });
  await arrive(page, ['Q90', 'q', 'pending', 'Asked while blocked']);
  check(await bellState(page) === 'blocked' && (await desk(page)).shown.length === 0, `the permission was taken away: ${await bellState(page)}`);
  // Permitted, but the browser refuses to make one for a page (Chrome on Android): not available from then on.
  await page.evaluate(() => { const desk = window.fixture.desk; desk.permission = 'granted'; desk.refuses = true; });
  check(await bellState(page) === 'blocked', 'the row follows the browser when the page next renders');
  await arrive(page, ['Q91', 'q', 'pending', 'Asked where none can be made']);
  seen = await desk(page);
  check(seen.shown.length === 0 && await bellState(page) === 'unavailable', `a refused notification makes the row say so: ${await bellState(page)}`);
});

for (const [width, height] of [[390, 844], [1280, 800]]) {
  await scenario(`layout ${width}: the menu says each state of the notifications in its own words, whole, legible and on a row like the others, light and dark`, width, height, async (page, check) => {
    await page.click('.r-user-button');
    const words = new Set();
    for (const scheme of ['light', 'dark']) {
      await page.emulateMedia({ colorScheme: scheme }); await settle(page);
      for (const [state, permission, chosen] of [['off', 'default', false], ['on', 'granted', true], ['blocked', 'denied', true], ['unavailable', 'unavailable', false]]) {
        await page.evaluate(([permission, chosen]) => { const f = window.fixture; f.desk.permission = permission; f.desk.chosen = chosen; f.live.emit(); }, [permission, chosen]); await settle(page);
        check(await bellState(page) === state, `${scheme}: ${state} is ${await bellState(page)}`);
        const seen = await page.evaluate(() => {
          const parse = (value) => value.match(/[\d.]+/g).slice(0, 3).map(Number);
          const lum = (c) => { const [r, g, b] = c.map((v) => { v /= 255; return v <= 0.03928 ? v / 12.92 : ((v + 0.055) / 1.055) ** 2.4; }); return 0.2126 * r + 0.7152 * g + 0.0722 * b; };
          const menu = document.querySelector('.r-menu'), row = menu.querySelector('[data-act="notify"]'), state = row.querySelector('.r-menu-state'), frame = menu.getBoundingClientRect(), box = row.getBoundingClientRect();
          const ground = lum(parse(getComputedStyle(menu).backgroundColor)), contrast = (node) => { const ink = lum(parse(getComputedStyle(node).color)); return (Math.max(ink, ground) + 0.05) / (Math.min(ink, ground) + 0.05); };
          return { words: state.textContent, theme: document.documentElement.dataset.theme, menu: [frame.left, frame.right], inside: frame.left >= 0 && frame.right <= innerWidth && state.getBoundingClientRect().right <= box.right,
            whole: state.scrollWidth <= state.clientWidth && state.getClientRects().length === 1, same: box.height === menu.querySelector('[data-act="theme"]').getBoundingClientRect().height, contrast: Math.min(contrast(row), contrast(state)) };
        });
        check(seen.theme === scheme, `the page is ${scheme}`);
        check(seen.inside && seen.whole && seen.same, `${scheme} ${state}: the row is whole, inside the menu and the screen, as high as the others: ${JSON.stringify(seen)}`);
        check(seen.contrast >= 4.5, `${scheme} ${state}: contrast ${seen.contrast.toFixed(2)}`);
        if (scheme === 'light') words.add(seen.words.trim());
        if (shots !== null) { await mkdir(shots, { recursive: true }); await page.screenshot({ path: join(shots, `menu-${width}-${scheme}-${state}.png`) }); }
      }
    }
    check(words.size === 4 && !words.has(''), `each state has words of its own: ${[...words].join(' | ')}`);
  });
}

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

// The address and the browser's history.
const address = (page) => page.evaluate(() => window.location.hash);
const entries = (page) => page.evaluate(() => window.history.length);
const back = async (page) => { await page.goBack(); await settle(page); };
const forward = async (page) => { await page.goForward(); await settle(page); };
/** The fixture loaded anew on an address, as from a link or a bookmark. */
const follow = async (page, at) => { await page.goto('about:blank'); await page.goto(`${base}/fixture.html${at}`); await page.waitForFunction(() => window.fixture !== undefined); await settle(page); };
const current = (page) => page.evaluate(() => document.querySelector('.r-row-item[aria-current="true"]')?.dataset.key ?? null);
const watched = (page) => page.evaluate(() => window.fixture.live.watched);
const connect = (page) => page.evaluate(() => { const f = window.fixture; f.world.connection = 'live'; f.live.emit(); });
const loaded = (page) => page.evaluate(() => { const f = window.fixture; f.lists.loading = false; f.live.emit(); });
const said = (page) => page.locator('.r-toast[data-failed="true"]').count();

await scenario("a narrow screen: the browser's Back leads from a session to its list and Forward to the session again, and the page's own ways back are that Back", 390, 844, async (page, check) => {
  const title = '.r-s-title', row = '.r-row-item[data-key="route-2"]', arrow = '.r-s-head .r-back';
  const session = async () => (await page.locator(title).isVisible() ? text(page, title) : null);
  const made = await page.evaluate(() => window.fixture.made);
  check(made === '#/inbox' && await address(page) === '#/inbox', `the address says what is shown from when the page is made, before anything arrives: ${made}`);
  await page.click('.r-tabbar [data-v="sessions"]'); await settle(page);
  check(await address(page) === '#/sessions' && await session() === null, `the list of sessions has its address: ${await address(page)}`);
  await page.click(row); await settle(page);
  check(await address(page) === '#/sessions/s-rel' && await session() === 'release-notes', `an open session is named by its id: ${await address(page)}`);
  const length = await entries(page);
  await back(page);
  check(await address(page) === '#/sessions' && await session() === null && await page.locator(row).isVisible(), `Back shows the list: ${await address(page)}`);
  await forward(page);
  check(await address(page) === '#/sessions/s-rel' && await session() === 'release-notes', `Forward shows the session again: ${await address(page)}`);
  // The arrow and its key: no entry is added, and the session is still the one after the list.
  for (const [way, leave] of [['the arrow', () => page.click(arrow)], ['Escape', () => page.keyboard.press('Escape')]]) {
    await leave(); await settle(page);
    check(await address(page) === '#/sessions' && await session() === null && await entries(page) === length, `${way} shows the list and adds no entry: ${await address(page)}, ${await entries(page)} entries`);
    await forward(page);
    check(await session() === 'release-notes', `${way} was the browser's Back: Forward leads to the session`);
  }
  // A key opens another session in the entry of this one: the list is still the entry before it.
  await page.keyboard.press('j'); await settle(page);
  check(await address(page) === '#/sessions/s-scratch' && await entries(page) === length, `a key opens the next session in the same entry: ${await address(page)}`);
  await page.click(arrow); await settle(page);
  check(await address(page) === '#/sessions' && await session() === null, `the arrow shows the list: ${await address(page)}`);
  await forward(page);
  check(await address(page) === '#/sessions/s-scratch' && await session() !== null, `and was the browser's Back from there too: ${await address(page)}`);
  // The entry of the list has come to name another session since (a key opened it there): the arrow leads to the list all the same.
  await back(page); await page.keyboard.press('k'); await settle(page);
  check(await address(page) === '#/sessions/s-rel' && await entries(page) === length, `a key opens a session in the entry of the list: ${await address(page)}`);
  await forward(page); await page.click(arrow); await settle(page);
  check(await address(page) === '#/sessions' && await session() === null, `the arrow shows the list, not what its entry had come to name: ${await address(page)}`);
  // Over an item the name of the page leads to the inbox, which is the list of that item: the same way back.
  await page.click('.r-tabbar [data-v="inbox"]'); await page.click('[data-key="p-tide/Q41"] >> button'); await settle(page);
  const deep = await entries(page);
  await page.click('.r-brand'); await settle(page);
  check(await address(page) === '#/inbox' && !(await page.locator('.r-d-title').isVisible()) && await entries(page) === deep, `the name of the view on screen shows its list: ${await address(page)}`);
  await forward(page);
  check(await address(page) === '#/inbox/p-tide/Q41' && await page.locator('.r-d-title').isVisible(), `and the item is still the entry after it: ${await address(page)}`);
  // Enter in the filter opens a session as a click on its row does: Back leads to the list, still narrowed.
  await follow(page, '#/sessions');
  await page.evaluate(() => { const f = window.fixture; for (const key of ['route-5', 'route-6', 'route-7']) f.world.sessions.push({ ...f.world.sessions[0], key, id: `s-${key}`, name: key }); f.live.emit(); }); await settle(page);
  const before = await entries(page);
  await page.fill('input[data-draft="filter"]', 'release'); await settle(page);
  await page.keyboard.press('Enter'); await settle(page);
  check(await address(page) === '#/sessions/s-rel' && await session() === 'release-notes' && await entries(page) === before + 1, `Enter in the filter is an entry: ${await address(page)}, ${await entries(page) - before} more`);
  await back(page);
  check(await address(page) === '#/sessions' && await session() === null && await page.inputValue('input[data-draft="filter"]') === 'release' && await page.locator('.r-pane-list .r-row-item').count() === 1, `Back shows the list as it was narrowed: ${await address(page)}`);
  // Opened on a link, the session has no list before it: the arrow shows the list in place and does not leave the page.
  await follow(page, '#/sessions/s-rel');
  const alone = await entries(page);
  check(await session() === 'release-notes', 'the link shows its session over the list');
  await page.click(arrow); await settle(page);
  check(page.url() === `${base}/fixture.html#/sessions` && await session() === null && await page.locator(row).isVisible() && await entries(page) === alone, `the arrow stays in the page: ${page.url()}`);
});

await scenario('a wide screen: a view, an item or a session that the person chose is an entry of the history; what the page opens by itself, a key or an arrow is none', 1280, 800, async (page, check) => {
  const item = () => text(page, '.r-d-kicker .r-tag'), session = () => text(page, '.r-s-title');
  const at = async (fragment, length, what) => check(await address(page) === fragment && await entries(page) === length, `${what}: ${await address(page)}, ${await entries(page)} entries`);
  const length = await entries(page);
  await at('#/inbox/p-lantern/Q7', length, 'the item that is open beside the list is in the address');
  await page.keyboard.press('j'); await settle(page);
  await at('#/inbox/p-tide/Q39', length, 'a key moves the address and adds no entry');
  await page.click('[data-act="step"][data-v="1"]'); await settle(page);
  await at('#/inbox/p-tide/Q41', length, 'nor does an arrow');
  await page.click('.r-opt >> nth=0'); await page.click(primary); await settle(page);
  await at('#/inbox/p-tide/OA12', length, 'nor the next waiting item after an answer');
  await page.fill(draft, 'done on staging');
  await page.click('.r-nav [data-v="sessions"]'); await settle(page);
  await at('#/sessions/s-csv', length + 1, 'Sessions is one entry, with the session that opened beside the list');
  await page.keyboard.press('j'); await page.keyboard.press('j'); await page.keyboard.press('k'); await settle(page);
  await at('#/sessions/s-flaky', length + 1, 'keys in Sessions add none');
  await page.click('.r-nav [data-v="hosts"]'); await page.click('.r-nav [data-v="hosts"]'); await settle(page);
  await at('#/hosts', length + 2, 'Hosts is one entry, chosen twice');
  await back(page);
  check(await address(page) === '#/sessions/s-flaky' && await session() === 'flaky-tests' && await watched(page) === 'route-3', `Back shows Sessions with the session that was open, and reads it: ${await address(page)}`);
  await back(page);
  check(await address(page) === '#/inbox/p-tide/OA12' && await item() === 'OA12' && await page.inputValue(draft) === 'done on staging', `Back again shows the inbox with its item and what was written for it: ${await address(page)}`);
  await forward(page); await forward(page);
  check(await page.locator('.r-page-title').isVisible(), 'Forward twice shows Hosts');
  await at('#/hosts', length + 2, 'Back and Forward wrote no entry');
  // An item or a session that is clicked is an entry, also where one leads to the other.
  await back(page); await back(page);
  await page.click('[data-key="p-lantern/Q7"] >> button'); await settle(page);
  await at('#/inbox/p-lantern/Q7', length + 1, 'a clicked item is an entry');
  await page.click('.r-d-from .r-from'); await settle(page);
  await at('#/sessions/s-flaky', length + 2, 'so is the session it is from');
  await page.click('.r-mini-item'); await settle(page);
  await at('#/inbox/p-lantern/Q7', length + 3, 'and the item that waits on that session');
  await back(page); await back(page); await back(page);
  check(await address(page) === '#/inbox/p-tide/OA12' && await item() === 'OA12', `three times Back: ${await address(page)}`);
  // An address edited by hand is shown. One that names nothing of Reins is put right, in the entry the browser made for it.
  await page.evaluate(() => { window.location.hash = '#/hosts'; }); await settle(page);
  const edited = await entries(page);
  check(await page.locator('.r-page-title').isVisible(), 'an edited address is shown');
  await page.evaluate(() => { window.location.hash = '#/nowhere'; }); await settle(page);
  check(await page.locator('.r-page-title').isVisible(), 'an address that names nothing leaves the page as it is');
  await at('#/hosts', edited + 1, 'and is replaced by the address of what is shown');
  await page.evaluate(() => { window.location.hash = '#/sessions'; }); await settle(page);
  check(await address(page) === '#/sessions/s-flaky' && await session() === 'flaky-tests', `a wide screen has its open session in the address: ${await address(page)}`);
});

await scenario('a session that a wide screen opened by itself is not opened over its list by Back: turned narrow, the list is what shows', 1280, 800, async (page, check) => {
  await page.click('.r-nav [data-v="sessions"]'); await page.click('.r-nav [data-v="hosts"]'); await settle(page);
  await back(page);
  const length = await entries(page);
  check(await address(page) === '#/sessions/s-csv' && await page.locator('.r-s-title').isVisible(), `Back shows Sessions with its first session: ${await address(page)}`);
  await page.setViewportSize({ width: 390, height: 844 }); await settle(page);
  check(await page.locator('.r-pane-list .r-row-item').first().isVisible() && !(await page.locator('.r-s-title').isVisible()) && await address(page) === '#/sessions', `turned narrow, the list shows and the address is the list's: ${await address(page)}`);
  await page.setViewportSize({ width: 1280, height: 800 }); await settle(page);
  check(await address(page) === '#/sessions/s-csv' && await entries(page) === length, `turned wide, the session is in the address again, in the same entry: ${await address(page)}`);
});

for (const [width, height] of [[390, 844], [1280, 800]]) {
  await scenario(`links ${width}: a link opens its session as soon as the page is connected and its item as soon as the lists hold it, and nothing else before`, width, height, async (page, check) => {
    const reads = () => page.evaluate(() => window.fixture.live.calls.filter((call) => call.call === 'read').map((call) => call.key).join(' '));
    const asked = () => page.evaluate(() => window.fixture.live.calls.filter((call) => call.call === 'network').length);
    const view = () => page.locator(`${width > 720 ? '.r-nav' : '.r-tabbar'} [aria-current="page"]`).getAttribute('data-v');
    const item = async () => (await page.locator('.r-d-title').isVisible() ? text(page, '.r-d-kicker .r-tag') : null);
    const session = async () => (await page.locator('.r-s-title').isVisible() ? text(page, '.r-s-title') : null);
    // An item that no longer waits is listed under All only.
    await follow(page, '#/inbox/p-tide/Q38');
    check(await item() === 'Q38' && await page.getAttribute('[data-act="tab"][data-v="all"]', 'aria-pressed') === 'true', `an answered item is opened under All: ${await item()}`);
    check(await address(page) === '#/inbox/p-tide/Q38' && await reads() === 'p-tide/Q38' && await page.locator('.r-toast').count() === 0, `it is the one item read, and its address stays: ${await reads()}`);
    await follow(page, '#/sessions/s-rel');
    check(await session() === 'release-notes' && await watched(page) === 'route-2' && await address(page) === '#/sessions/s-rel', `a session is opened and read: ${await session()}`);
    await follow(page, '#/hosts');
    check(await page.locator('.r-page-title').isVisible() && await asked() === 1, 'Hosts is shown with the state of the tailnet');

    // A page that was just opened is not connected. The sessions come with the connection: the one of the link is
    // opened then, while the lists of the inboxes are still being read.
    const reading = () => page.evaluate(() => window.fixture.lists.loading);
    await follow(page, '?late#/sessions/s-rel');
    const length = await entries(page);
    check(await view() === 'sessions' && await session() === null && await current(page) === null && await watched(page) === null && await address(page) === '#/sessions/s-rel', `the view is shown at once, and no session before the page is connected, not the first one either: ${await current(page)}`);
    await connect(page); await settle(page);
    check(await reading() && await session() === 'release-notes' && await watched(page) === 'route-2' && await current(page) === 'route-2', `connected, the session of the link is opened without waiting for the inboxes: ${await session()}`);
    check(await address(page) === '#/sessions/s-rel' && await entries(page) === length, 'in the entry of the link');
    // An item comes with the list of its inbox, which may be read after others: until it is there nothing is opened
    // in its place, read or said, and it is opened when its list has come, whatever is still being read.
    await follow(page, '?late#/inbox/p-tide/OA12');
    await page.evaluate(() => { const f = window.fixture; window.held = f.world.items.splice(f.world.items.findIndex((entry) => entry.key === 'p-tide/OA12'), 1); });
    await connect(page); await settle(page);
    check(await view() === 'inbox' && await item() === null && await reads() === '' && await said(page) === 0 && await address(page) === '#/inbox/p-tide/OA12', `while its list is being read no item is opened, read or said to be missing: ${await reads()}`);
    await page.evaluate(() => { const f = window.fixture; f.world.items.push(...window.held); f.live.emit(); }); await settle(page);
    check(await reading() && await item() === 'OA12' && await reads() === 'p-tide/OA12' && await address(page) === '#/inbox/p-tide/OA12', `the item of the link is opened when the lists hold it, and no other: ${await item()}, read ${await reads()}`);
    // The person did not wait for the connection: what a key or a click opened instead stays, and the link is not opened over it.
    await follow(page, '?late#/sessions/s-rel');
    await page.keyboard.press('j'); await settle(page);
    check(await session() === 'csv-import' && await address(page) === '#/sessions/s-csv', `a key opens the first session and the address follows: ${await address(page)}`);
    await connect(page); await loaded(page); await settle(page);
    check(await session() === 'csv-import' && await watched(page) === 'route-1' && await address(page) === '#/sessions/s-csv', `the session of the link is not opened over it: ${await session()}`);
    await follow(page, '?late#/inbox/p-tide/OA12');
    await page.keyboard.press('j'); await settle(page);
    check(await item() === 'Q7' && await address(page) === '#/inbox/p-lantern/Q7', `a key opens the first item and the address follows: ${await address(page)}`);
    await connect(page); await loaded(page); await settle(page);
    check(await item() === 'Q7' && await address(page) === '#/inbox/p-lantern/Q7', `the item of the link is not opened over it: ${await item()}`);
    await follow(page, '?late#/inbox/p-tide/OA12');
    await page.locator('.r-tabbar [data-v="sessions"], .r-nav [data-v="sessions"]').locator('visible=true').first().click(); await settle(page);
    check(await view() === 'sessions' && await current(page) === (width > 720 ? 'route-1' : null), `Sessions is shown as it is without a link: ${await current(page)}`);
    await connect(page); await loaded(page); await settle(page);
    check(await view() === 'sessions' && await address(page) === (width > 720 ? '#/sessions/s-csv' : '#/sessions'), `and the item of the link does not take its place: ${await address(page)}`);
    // The state of the tailnet cannot be read before the page is connected: it is asked for once it is.
    await follow(page, '?late#/hosts');
    check(await view() === 'hosts' && await asked() === 0, 'nothing is asked of a page that is not connected');
    await connect(page); await settle(page);
    check(await asked() === 1 && await page.locator('[aria-label="Tailnet"] [role="alert"]').count() === 0 && (await text(page, '[aria-label="Tailnet"] .r-card-head')).includes('off'), 'connected, Hosts has the state of the tailnet');
  });
}

await scenario('a link to a session that is not connected, or to an item that is gone, shows the list, says so once and leaves the address of the list', 390, 844, async (page, check) => {
  const list = () => page.locator('.r-pane-list .r-row-item').first().isVisible();
  await follow(page, '#/sessions/s-gone');
  check(await said(page) === 1 && await page.locator('.r-toast').count() === 1, 'it is said, as something that was not done');
  check(await address(page) === '#/sessions' && await list() && !(await page.locator('.r-s-title').isVisible()), `the list is shown under its own address: ${await address(page)}`);
  await page.waitForFunction(() => document.querySelector('.r-toast') === null);
  await page.evaluate(() => window.fixture.live.emit()); await settle(page);
  check(await said(page) === 0 && await address(page) === '#/sessions', 'and it is not said again');
  for (const gone of ['#/inbox/p-tide/Q999', '#/inbox/p-nowhere/Q41']) {
    await follow(page, gone);
    check(await said(page) === 1 && await address(page) === '#/inbox' && await list() && !(await page.locator('.r-d-title').isVisible()), `${gone} shows the inbox: ${await address(page)}`);
  }
  // An address that is edited while something is open over the list: what it names is not there, and the list is shown.
  await page.click('.r-tabbar [data-v="sessions"]'); await page.click('.r-row-item[data-key="route-2"]'); await settle(page);
  await page.waitForFunction(() => document.querySelector('.r-toast') === null);
  await page.evaluate(() => { window.location.hash = '#/sessions/s-gone'; }); await settle(page);
  check(await said(page) === 1 && await address(page) === '#/sessions' && await list() && !(await page.locator('.r-s-title').isVisible()), `the session that was open does not stand for the one that is missing: ${await address(page)}`);
  // Whether a session is there is known with the connection, which brings all of them: not before, and without
  // waiting for the lists of the inboxes.
  await follow(page, '?late#/sessions/s-gone');
  check(await said(page) === 0 && await address(page) === '#/sessions/s-gone', 'no session is said to be missing before the page is connected');
  await connect(page); await settle(page);
  check(await page.evaluate(() => window.fixture.lists.loading) && await said(page) === 1 && await address(page) === '#/sessions', `connected, it is said while the inboxes are still being read: ${await address(page)}`);
  // Whether an item is there is known only when every list was read.
  await follow(page, '?late#/inbox/p-tide/Q999');
  await connect(page); await settle(page);
  check(await said(page) === 0 && await address(page) === '#/inbox/p-tide/Q999', `no item is said to be missing while the lists are being read: ${await address(page)}`);
  await loaded(page); await settle(page);
  check(await said(page) === 1 && await address(page) === '#/inbox' && await list(), `read without it, it is: ${await address(page)}`);
  // A wide screen opens the first session beside the list, as it does without a link, and the address names that one.
  await page.setViewportSize({ width: 1280, height: 800 });
  await follow(page, '#/sessions/s-gone');
  check(await said(page) === 1 && await current(page) === 'route-1' && await address(page) === '#/sessions/s-csv', `on a wide screen: ${await address(page)}`);
});

await scenario("the addresses of the account pages are not the page's: it keeps its open session and writes nothing until the address is its own again", 1280, 800, async (page, check) => {
  const box = 'textarea[data-draft="session"]';
  await page.click('.r-nav [data-v="sessions"]'); await page.click('.r-row-item[data-key="route-2"]'); await page.fill(box, 'kept'); await settle(page);
  await page.evaluate(() => { window.location.hash = '#account/tokens'; }); await settle(page);
  const length = await entries(page);
  await page.evaluate(() => { const f = window.fixture; f.world.sessions[0].busy = false; f.live.emit(); }); await settle(page);
  check(await address(page) === '#account/tokens' && await page.evaluate(() => window.history.state) === null && await entries(page) === length, `the address and its entry are left alone: ${await address(page)}`);
  check(await text(page, '.r-s-title') === 'release-notes' && await watched(page) === 'route-2', 'the session stays open');
  // The account module leaves its pages for an address without a fragment, and says so as a change of the fragment.
  await page.evaluate(() => { window.history.pushState(null, '', window.location.pathname + window.location.search); });
  const left = await entries(page);
  await page.evaluate(() => window.dispatchEvent(new HashChangeEvent('hashchange'))); await settle(page);
  check(await address(page) === '#/sessions/s-rel' && await entries(page) === left, `no fragment: the page writes what it has, in that entry: ${await address(page)}`);
  check(await text(page, '.r-s-title') === 'release-notes' && await page.inputValue(box) === 'kept', 'and still shows it, with what was written');
  await back(page);
  check(await address(page) === '#account/tokens' && await text(page, '.r-s-title') === 'release-notes', 'Back onto an account page changes nothing of the page');
  await back(page);
  check(await address(page) === '#/sessions/s-rel' && await page.inputValue(box) === 'kept', `and Back from it shows what the address says: ${await address(page)}`);
});

// The shared account module as the page loads it, over a server without runtime accounts: it has access tokens only.
const withAccounts = async (page) => {
  await page.evaluate(async () => {
    const { encodeAccountResponse, UEBA_MEDIA_TYPE } = await import('/assets/account/account-ueba.js');
    window.fetch = async (path, init) => {
      if (new Headers(init.headers).get('Accept') !== UEBA_MEDIA_TYPE) return new Response(null, { status: 406 });
      const answer = (status, body) => new Response(encodeAccountResponse('GET', path, status, body), { status, headers: { 'Content-Type': UEBA_MEDIA_TYPE } });
      return path === '/api/account/v1'
        ? answer(200, { user: { id: 'u-1', actor: 'a-1', login: 'mira', displayName: 'Mira' }, tokens: [], scopes: ['api'] }) : answer(404, { error: { code: 'not-found', message: '' } });
    };
  });
  await page.addScriptTag({ type: 'module', url: '/assets/account/account.js' });
  await settle(page);
};
const openAccount = async (page) => { await page.click('.r-user-button'); await page.click('.r-menu [data-account-settings]'); await page.waitForSelector('[data-account-outlet] .account-section'); await settle(page); };
for (const [width, height] of [[1280, 800], [390, 844]]) await scenario(`account page at ${width}: the header stays above it and leads away from it; what was open is as it was left`, width, height, async (page, check) => {
  const box = 'textarea[data-draft="session"]', narrow = width === 390, bar = narrow ? '.r-tabbar' : '.r-nav';
  const outlet = page.locator('[data-account-outlet]'), main = page.locator('#main'), header = page.locator('.r-masthead');
  await withAccounts(page);
  await page.click(`${bar} [data-v="sessions"]`); await page.click('.r-row-item[data-key="route-2"]'); await page.fill(box, 'kept'); await settle(page);
  await openAccount(page);
  const shown = async () => await header.isVisible() && await page.locator(bar).isVisible() && await outlet.isVisible() && !(await main.isVisible());
  check(await address(page) === '#account/tokens' && await shown(), 'the account page is shown between the header and nothing of the page itself');
  check(await page.locator('[aria-current="page"][data-act="nav"]').count() === 0, 'no view is named as the open one');
  const [head, place, list, below] = await page.evaluate(() => ['.r-masthead', '[data-account-outlet]', '.account-list-head', '.account-list-head + *'].map((found) => { const { top, bottom } = document.querySelector(found).getBoundingClientRect(); return { top, bottom }; }));
  check(head.top === 0 && place.top === head.bottom && list.bottom <= below.top, `nothing of it is under the header or under its own heading: ${JSON.stringify([head, place, list, below])}`);
  check(await page.evaluate(() => document.documentElement.scrollWidth <= window.innerWidth && document.documentElement.scrollHeight <= window.innerHeight), 'the page itself does not scroll');
  // The header lives on: a snapshot changes its count, its menu opens, and Escape closes that menu and nothing else.
  await page.evaluate(() => { const f = window.fixture; f.world.items = f.world.items.filter((item) => item.id !== 'Q7'); f.live.emit(); }); await settle(page);
  check(await shown() && await text(page, `${bar} [data-v="inbox"] .r-count`) === '4', 'a snapshot is seen in the header and does not uncover the page');
  await page.click('.r-user-button'); await settle(page);
  check(await page.locator('.r-menu').isVisible(), 'the menu opens');
  await page.keyboard.press('Escape'); await page.keyboard.press('j'); await settle(page);
  check(await page.locator('.r-menu').count() === 0 && await shown() && await watched(page) === 'route-2', 'Escape closes it; no key reaches the page under the account page');
  await page.click(`${bar} [data-v="sessions"]`); await settle(page);
  check(await main.isVisible() && !(await outlet.isVisible()) && await page.locator(`${bar} [data-v="sessions"][aria-current="page"]`).count() === 1, 'the name of the view that was open leads back to it');
  if (narrow) { check(await address(page) === '#/sessions', `to its list: ${await address(page)}`); await page.click('.r-row-item[data-key="route-2"]'); await settle(page); }
  check(await address(page) === '#/sessions/s-rel' && await page.inputValue(box) === 'kept', `the session has what was written for it: ${await address(page)}`);
  await openAccount(page);
  await page.click('.r-brand'); await settle(page);
  check(await main.isVisible() && (await address(page)).startsWith('#/inbox') && await page.locator('.r-row-item').first().isVisible(), `the name of the page leads to the inbox: ${await address(page)}`);
  await back(page);
  check(await address(page) === '#account/tokens' && await shown(), 'Back shows the account page again');
});

await scenario('Back and Forward show the session that was open with what was written for it: the same connection, also one that has left; nothing is sent', 1280, 800, async (page, check) => {
  const box = 'textarea[data-draft="session"]';
  const prompts = () => page.evaluate(() => window.fixture.live.calls.filter((call) => call.call === 'prompt').length);
  // Two connections with one session id have one address.
  await page.evaluate(() => { const f = window.fixture; f.world.sessions.push({ ...f.world.sessions[1], key: 'route-9' }); f.live.emit(); });
  await page.click('.r-nav [data-v="sessions"]');
  await page.click('.r-row-item[data-key="route-2"]'); await page.fill(box, 'for the first');
  await page.click('.r-row-item[data-key="route-9"]'); await page.fill(box, 'for the second');
  await page.click('.r-row-item[data-key="route-1"]'); await settle(page);
  check(await page.inputValue(box) === '', 'another session has its own box');
  await back(page);
  check(await address(page) === '#/sessions/s-rel' && await current(page) === 'route-9' && await watched(page) === 'route-9' && await page.inputValue(box) === 'for the second', `Back shows the connection that was open, not the first of its id: ${await current(page)}`);
  await back(page);
  check(await address(page) === '#/sessions/s-rel' && await current(page) === 'route-2' && await page.inputValue(box) === 'for the first', `and before it the other one: ${await current(page)}`);
  await forward(page); await forward(page);
  check(await current(page) === 'route-1' && await page.inputValue(box) === '', 'Forward twice shows the third with its empty box');
  // The second connection ends. Back shows it as it is now: nothing can be sent on it.
  await page.evaluate(() => { const f = window.fixture; f.world.sessions = f.world.sessions.filter((session) => session.key !== 'route-9'); f.live.emit(); });
  await back(page);
  check(await page.locator('.r-composer [role="alert"]').isVisible() && await page.inputValue('.r-composer textarea[readonly]') === 'for the second' && await page.locator(primary).count() === 0, 'a session that has left is shown with its text for copying, and no way to send');
  await page.focus('.r-composer textarea[readonly]'); await page.keyboard.press('Control+Enter'); await settle(page);
  check(await prompts() === 0, 'nothing was sent by any of this');
  // The first connection goes on with another session. The entry that was made for it names the session it had then.
  await page.evaluate(() => { const f = window.fixture; Object.assign(f.world.sessions[1], { id: 's-next', name: 'what came next' }); f.live.emit(); });
  await back(page);
  check(await said(page) === 1 && await current(page) === null && await watched(page) === null, `a connection that has another session now is not shown for the one it had: ${await current(page)}`);
});

await scenario('a reload returns to the connection that its entry had open while that one is connected, and to the first of that session id once it is gone', 1280, 800, async (page, check) => {
  const second = () => page.evaluate(() => { const f = window.fixture; f.world.sessions.push({ ...f.world.sessions[1], key: 'route-9' }); });
  const reload = async () => { await page.reload(); await page.waitForFunction(() => window.fixture !== undefined); };
  await follow(page, '?late');
  await second(); await connect(page); await loaded(page);
  await page.click('.r-nav [data-v="sessions"]'); await page.click('.r-row-item[data-key="route-9"]'); await settle(page);
  check(await address(page) === '#/sessions/s-rel' && await current(page) === 'route-9', `the second of two connections with one session id is open: ${await current(page)}`);
  // The browser keeps what the page wrote with the entry across a reload.
  await reload(); await second(); await connect(page); await settle(page);
  check(await current(page) === 'route-9' && await watched(page) === 'route-9' && await address(page) === '#/sessions/s-rel', `reloaded with both connected, the entry shows its own connection, not the first in the list: ${await current(page)}`);
  await reload(); await connect(page); await settle(page);
  check(await current(page) === 'route-2' && await text(page, '.r-s-title') === 'release-notes' && await address(page) === '#/sessions/s-rel', `reloaded without it, the address means the first connected session of that id: ${await current(page)}`);
});

await scenario('a session that has left is read-only also while this page reconnects', 1280, 800, async (page, check) => {
  const box = 'textarea[data-draft="session"]';
  await page.click('.r-nav [data-v="sessions"]'); await page.click('.r-row-item[data-key="route-2"]'); await page.fill(box, 'for the notes');
  await page.click('.r-row-item[data-key="route-1"]'); await settle(page);
  // The session leaves, and then the page loses its own connection.
  await page.evaluate(() => { const f = window.fixture; f.world.sessions = f.world.sessions.filter((session) => session.key !== 'route-2'); f.live.emit(); f.world.connection = 'lost'; f.live.emit(); }); await settle(page);
  await back(page);
  check(await text(page, '.r-s-title') === 'release-notes' && await page.locator('.r-composer [role="alert"]').isVisible(), 'Back shows the session that left, as disconnected');
  check(await page.inputValue('.r-composer textarea[readonly]') === 'for the notes' && await page.locator(box).count() === 0 && await page.locator(primary).count() === 0, 'its text is there for copying, in no box that can be written in or sent from');
});

for (const [width, height] of [[390, 844], [1280, 800]]) {
  await scenario(`waiting ${width}: while an address names an item that cannot be opened yet, no other item stands under it`, width, height, async (page, check) => {
    const nav = (view) => page.locator(`.r-tabbar [data-v="${view}"], .r-nav [data-v="${view}"]`).locator('visible=true').first().click();
    const leave = async () => { const arrow = page.locator('.r-detail-bar .r-back:visible'); if (await arrow.count()) await arrow.click(); };
    // The list of one project is still being read; an item of another is open, with an answer begun.
    await follow(page, '?late');
    await page.evaluate(() => { const f = window.fixture; window.held = f.world.items.splice(f.world.items.findIndex((entry) => entry.key === 'p-lantern/Q7'), 1); });
    await connect(page); await settle(page);
    await page.click('[data-key="p-tide/Q41"] >> button'); await page.fill(draft, 'reject the file'); await settle(page);
    await leave(); await nav('sessions'); await settle(page);
    await page.evaluate(() => { window.location.hash = '#/inbox/p-lantern/Q7'; }); await settle(page);
    check(await page.locator(draft).count() === 0 && await page.locator('.r-d-title').count() === 0 && await current(page) === null, `no item is open under the address of another, and no answer form: ${await current(page)}`);
    check(await page.locator('.r-pane-list .r-row-item[data-key="p-tide/Q41"]').isVisible() && await address(page) === '#/inbox/p-lantern/Q7' && await said(page) === 0, `the inbox shows its list, and the address waits: ${await address(page)}`);
    await page.evaluate(() => { const f = window.fixture; f.world.items.push(...window.held); f.live.emit(); }); await settle(page);
    check(await page.locator('.r-d-title').isVisible() && await text(page, '.r-d-kicker .r-tag') === 'Q7' && await address(page) === '#/inbox/p-lantern/Q7', 'the item of the address opens when its list holds it');
    await leave(); await page.click('[data-key="p-tide/Q41"] >> button'); await settle(page);
    check(await page.inputValue(draft) === 'reject the file', `what was written for the earlier item is there when it is opened again: ${await page.inputValue(draft)}`);
  });
}

await scenario('a key that moves to another session ends the wait for a link, also between two connections of one session id', 1280, 800, async (page, check) => {
  await page.evaluate(() => { const f = window.fixture; f.world.sessions.push({ ...f.world.sessions[1], key: 'route-9' }); f.live.emit(); });
  await page.click('.r-nav [data-v="sessions"]'); await page.click('.r-row-item[data-key="route-2"]'); await settle(page);
  // The page loses its connection, and the address of the open session is written by hand, spelled in another way:
  // what it names waits for the connection, and is what is open.
  await page.evaluate(() => { const f = window.fixture; f.world.connection = 'lost'; f.live.emit(); window.location.hash = '#/sessions/s%2Drel'; }); await settle(page);
  check(await current(page) === 'route-2' && await address(page) === '#/sessions/s%2Drel', `an address that names what is open changes nothing: ${await current(page)}`);
  await page.keyboard.press('j'); await settle(page);
  check(await current(page) === 'route-9', `a key moves to the other connection of that id: ${await current(page)}`);
  await connect(page); await settle(page);
  check(await current(page) === 'route-9' && await watched(page) === 'route-9' && await address(page) === '#/sessions/s-rel', `connected again, the connection that was moved to stays open: ${await current(page)}`);
});

await scenario("the page's own way back to the list ends the wait for a link: the session is not opened again over the list", 390, 844, async (page, check) => {
  const title = '.r-s-title', row = '.r-row-item[data-key="route-2"]';
  await page.click('.r-tabbar [data-v="sessions"]'); await page.click(row); await settle(page);
  // The page loses its connection, and the address of the open session is written by hand, spelled in another way.
  await page.evaluate(() => { const f = window.fixture; f.world.connection = 'lost'; f.live.emit(); window.location.hash = '#/sessions/s%2Drel'; }); await settle(page);
  check(await page.locator(title).isVisible() && await address(page) === '#/sessions/s%2Drel', `the session stays open, and what the address names waits for the connection: ${await address(page)}`);
  await page.click('.r-s-head .r-back'); await settle(page);
  check(await page.locator(row).isVisible() && !(await page.locator(title).isVisible()), 'the arrow shows the list');
  await connect(page); await settle(page);
  check(await page.locator(row).isVisible() && !(await page.locator(title).isVisible()) && await address(page) === '#/sessions', `connected again, the list is still what shows: ${await address(page)}`);
});

await scenario('a screen that turns wide while a link waits does not end the wait: the link opens', 390, 844, async (page, check) => {
  await follow(page, '?late#/sessions/s-rel');
  await page.setViewportSize({ width: 1280, height: 800 }); await settle(page);
  check(await current(page) === null && await address(page) === '#/sessions/s-rel', `turned wide, no session is opened in its place: ${await current(page)}`);
  await connect(page); await settle(page);
  check(await current(page) === 'route-2' && await text(page, '.r-s-title') === 'release-notes' && await address(page) === '#/sessions/s-rel', `connected, the session of the link is opened: ${await current(page)}`);
});

const misplaced = (page) => page.evaluate(() => {
  const out = [], vw = innerWidth, vh = innerHeight;
  if (document.documentElement.scrollWidth > vw) out.push(`document ${document.documentElement.scrollWidth}>${vw}`);
  for (const el of document.querySelectorAll('#main *')) { const r = el.getBoundingClientRect(); if (r.width === 0 || getComputedStyle(el).visibility === 'hidden' || el.closest('.r-md-table table') !== null) continue; if (r.right > vw + 0.5 || r.left < -0.5) { out.push(`outside: ${el.className} ${Math.round(r.left)}..${Math.round(r.right)}`); break; } }
  for (const el of document.querySelectorAll('.r-composer, .r-tabbar')) { const r = el.getBoundingClientRect(); if (r.height > 0 && r.bottom > vh + 1) out.push(`${el.className} below the viewport`); }
  return out;
});
// ── Markdown ─────────────────────────────────────────────────────────────────────────────────────────────────────
// A text with every construct that is rendered, and with what must stay text: markup, and links to anything but an
// http or https address.
const EVERY = [
  '# Title', '## Export works', '',
  'First line of a paragraph', 'second line with **bold**, *italic*, __bold__, _italic_, ~~struck~~, `code` and snake_case_names.', '',
  '### Findings', '#### Four', '##### Five', '###### Six', '',
  '- **Rounding** per line', '  - Fixed in `invoiceTotal`, [export.ts](src/billing/export.ts)', '    - deeper', '- The old script wrote <br> there', '',
  '3. Third', '4. Fourth:', '   1. inner', '',
  '- [x] Done', '- [ ] Open', '',
  '```ts', 'const a = "<b>**not bold**</b>";', '```', '',
  '| Check | Before | After |', '|:--|--:|:-:|', '| Rows | 1,293 | `1,284` |', '',
  '> The ledger is the source.', '> > An export never corrects it.', '',
  '---', '',
  '[notes](https://ok.example/docs#a), <https://ok.example/auto>, https://ok.example/bare.',
  '![chart](https://ok.example/chart.png) ![local](charts/a.png)',
  '[js](javascript:window.__xss=1) [file](file:///etc/hosts) [mail](mailto:a@b.example) [data](data:text/html,<script>window.__xss=1</script>) [rel](/path) [net](//host/path) <javascript:window.__xss=1>',
  '<img src=x onerror="window.__xss=1"> <script>window.__xss=1</script> &amp; <a href="javascript:window.__xss=1">x</a>',
].join('\n');
const EVERY_ELEMENTS = ['h1', 'h2', 'p(strong em strong em del code)', 'h3', 'h4', 'h5', 'h6',
  'ul(li(strong ul(li(code span.r-md-target) li)) li)', 'ol(li li(ol(li)))', 'ul(li.r-md-task(span.r-md-box(svg(path))) li.r-md-task(span.r-md-box))',
  'pre.r-md-code(span.r-md-lang code)', 'div.r-md-table(table(thead(tr(th th.r-md-right th.r-md-center)) tbody(tr(td td.r-md-right td.r-md-center(code)))))',
  'blockquote(p p)', 'hr', `p(a a a a${' span.r-md-target'.repeat(7)})`].join(' ');
const EVERY_LINKS = [['https://ok.example/docs#a', 'notes'], ['https://ok.example/auto', 'https://ok.example/auto'], ['https://ok.example/bare', 'https://ok.example/bare'], ['https://ok.example/chart.png', 'chart']];
const EVERY_ATTRIBUTES = ['aria-hidden', 'aria-label', 'class', 'd', 'data-done', 'href', 'rel', 'role', 'start', 'target', 'viewBox'];
// What a rendered text is made of: its elements as they nest, its links, and every attribute name under it.
const rendered = (page, selector) => page.locator(selector).last().evaluate((root) => {
  const outline = (element) => `${element.localName}${[...element.classList].filter((name) => name.startsWith('r-md-')).map((name) => `.${name}`).join('')}${element.children.length === 0 ? '' : `(${[...element.children].map(outline).join(' ')})`}`;
  const all = [...root.querySelectorAll('*')];
  return { elements: [...root.children].map(outline).join(' '), text: root.textContent,
    links: [...root.querySelectorAll('a')].map((link) => [link.getAttribute('href'), link.textContent, link.getAttribute('target'), link.getAttribute('rel')]),
    attributes: [...new Set(all.flatMap((element) => element.getAttributeNames()))].sort(),
    targets: [...root.querySelectorAll('.r-md-target')].map((target) => target.textContent),
    foreign: all.filter((element) => element.matches('img, script, iframe, style, object, embed, form, input, button, base, link, meta, [style]') || element.getAttributeNames().some((name) => name.startsWith('on'))).length };
});
const everything = async (page, check, selector, where) => {
  const found = await rendered(page, selector);
  check(found.elements === EVERY_ELEMENTS, `${where}: the elements of the text, and no others: ${found.elements}`);
  check(JSON.stringify(found.links) === JSON.stringify(EVERY_LINKS.map(([href, shown]) => [href, shown, '_blank', 'noopener noreferrer'])), `${where}: links to http and https addresses alone, each in a new tab without an opener: ${JSON.stringify(found.links)}`);
  check(JSON.stringify(found.targets) === JSON.stringify(['src/billing/export.ts', 'charts/a.png', 'javascript:window.__xss=1', 'file:///etc/hosts', 'mailto:a@b.example', 'data:text/html,<script>window.__xss=1</script>', '/path', '//host/path'].map((target) => `(${target})`)), `${where}: every other target is shown as text: ${JSON.stringify(found.targets)}`);
  check(found.foreign === 0 && JSON.stringify(found.attributes) === JSON.stringify(EVERY_ATTRIBUTES), `${where}: no image, script, frame, style or handler, and no attribute but the renderer's own: ${found.foreign}, ${found.attributes}`);
  check(found.text.includes('<img src=x onerror="window.__xss=1"> <script>window.__xss=1</script> &amp; <a href="javascript:window.__xss=1">x</a>') && found.text.includes('const a = "<b>**not bold**</b>";') && found.text.includes('wrote <br> there'), `${where}: markup and character references are shown as written`);
  check(await page.evaluate(() => window.__xss === undefined), `${where}: nothing of the text ran`);
};
// One more entry of any kind, as `say` adds a reply.
const add = (page, route, kind, text, label = '') => page.evaluate(([route, kind, text, label]) => {
  const f = window.fixture;
  f.arrived = (f.arrived ?? 9000) + 1;
  f.world.transcripts[route].push({ key: f.arrived, at: null, kind, label, text, cut: false, failed: false });
  f.live.emit();
}, [route, kind, text, label]);
// How many texts the page has parsed: the counter of the module the page itself loaded.
const parses = (page) => page.evaluate(async () => (await import('/t/web/src/markdown.js')).parseCount());

await scenario('Markdown: a reply and an item\'s context are made of the elements of their text and no others; only an http or https address is a link', 1280, 800, async (page, check) => {
  await page.evaluate((every) => { const f = window.fixture, item = f.world.items[0]; item.context = every; item.rev++; f.live.emit(); }, EVERY);
  await page.click('[data-key="p-tide/Q41"] >> button'); await settle(page);
  await everything(page, check, '.r-detail .r-prose:not(.r-quote) > .r-md-flow', 'an item\'s context');
  check(await page.locator('.r-md-flow ol[start="3"]').count() === 1 && await page.locator('.r-md-flow ol:not([start])').count() === 1, 'a list of numbers begins with its first number');
  check(await page.locator('.r-md-box[data-done]').count() === 1 && await page.locator('.r-md-box').count() === 2 && await page.locator('.r-md-flow :is(input, button, [tabindex])').count() === 0, 'a task has a box, ticked or not, that is no control');
  await openSession(page, 'csv-import');
  await say(page, 'route-1', EVERY); await settle(page);
  await everything(page, check, '.r-line-assistant .r-line-text > .r-md-flow', 'a reply');
  check(await text(page, '.r-line-assistant:last-child .r-md-lang') === 'ts' && await text(page, '.r-line-assistant:last-child .r-md-code code') === 'const a = "<b>**not bold**</b>";', 'a fenced block shows its label and its text');
});

await scenario('Markdown: an item\'s instructions, recommendation and answer are rendered; its title, options and history, and a session\'s thoughts, calls, output and notes stay as written', 1280, 800, async (page, check) => {
  const marked = '**bold** `code` [link](https://ok.example/) <b>b</b>';
  const plain = (selector) => page.locator(selector).evaluateAll((found, marked) => found.length > 0 && found.every((element) => element.children.length === 0 && element.textContent.includes(marked)), marked);
  const rich = (selector) => page.locator(selector).evaluateAll((found) => found.length === 1 && found[0].querySelectorAll(':scope > .r-md-flow > p > :is(strong, code, a[href="https://ok.example/"])').length === 3 && found[0].querySelector('b') === null);
  await page.evaluate((marked) => {
    const f = window.fixture, [question, action] = f.world.items;
    Object.assign(question, { title: marked, context: marked, options: [marked, 'Other'], recommendation: marked, rev: question.rev + 1 });
    question.activity.push({ kind: 'followup', text: marked, at: question.updated });
    Object.assign(action, { instructions: marked, rev: action.rev + 1 });
    f.live.emit();
  }, marked);
  await page.click('[data-key="p-tide/Q41"] >> button'); await settle(page);
  check(await rich('.r-detail .r-prose:not(.r-quote)') && await rich('.r-detail .r-prose.r-quote-agent'), 'context and recommendation are rendered');
  check(await plain('.r-d-title') && await plain('.r-opt >> nth=0 >> .r-opt-text') && await plain('.r-act .r-quote') && await plain('.r-row-item[aria-current="true"] .r-ri-title'), 'title, option and history are as written');
  await page.fill(draft, marked); await page.click(primary); await settle(page);
  check(await text(page, '.r-d-kicker .r-tag') === 'OA12' && await rich('.r-detail .r-steps'), 'instructions are rendered');
  await page.click('[data-act="tab"][data-v="all"]'); await page.click('[data-key="p-tide/Q41"] >> button'); await settle(page);
  check(await rich('.r-detail .r-prose.r-saved'), 'a saved answer is rendered');

  await openSession(page, 'csv-import');
  for (const [kind, label] of [['user', ''], ['thinking', ''], ['call', 'bash'], ['output', 'bash'], ['note', 'compaction']]) await add(page, 'route-1', kind, `${kind}: ${marked}\n# second line`, label);
  await settle(page);
  check(await page.locator('.r-line-user:has-text("user: ") .r-line-text').evaluate((prompt) => prompt.querySelectorAll(':scope > .r-md-flow > p > :is(strong, code, a), :scope > .r-md-flow > h1').length === 4), 'a prompt is rendered');
  for (const kind of ['thinking', 'call', 'output', 'note']) {
    const line = page.locator(`.r-line-${kind}`, { hasText: `${kind}: ` });
    check(await line.locator('.r-line-peek').evaluate((peek, marked) => peek.children.length === 0 && peek.textContent.endsWith(marked), marked), `${kind}: its one line is as written`);
    await line.locator('.r-line-row').evaluate((button) => button.click()); await settle(page);
    check(await line.locator('.r-line-text').evaluate((shown, source) => shown.children.length === 0 && shown.textContent === source, `${kind}: ${marked}\n# second line`), `${kind}: opened, it is as written`);
  }
});

await scenario('Markdown: a text is parsed once while it is on screen, and its elements stay: a new message parses that message alone, and what left the screen is forgotten', 1280, 800, async (page, check) => {
  await openSession(page, 'csv-import');
  for (let n = 0; n < 60; n++) await say(page, 'route-1', `## Step ${n}\n\n- **done** \`${n}\`\n- [log](https://ok.example/${n})`);
  await settle(page);
  const shown = await page.locator('.r-line-text > .r-md-flow').count(), before = await parses(page);
  await page.evaluate(() => { window.kept = [...document.querySelectorAll('.r-line-text > .r-md-flow *')]; });
  check(shown === 63, `the prompt and the replies are rendered: ${shown}`);
  for (let n = 0; n < 5; n++) await page.evaluate(() => { const f = window.fixture; f.world.sessions[1].busy = !f.world.sessions[1].busy; f.live.emit(); });
  await page.evaluate(() => { const f = window.fixture; f.world.connection = 'lost'; f.live.emit(); f.world.connection = 'live'; f.live.emit(); });
  await settle(page);
  check(await parses(page) === before, `snapshots that bring no new text parse nothing: ${await parses(page) - before}`);
  await say(page, 'route-1', 'One **new** reply.'); await say(page, 'route-1', 'One **new** reply.', 'bash'); await settle(page);
  check(await parses(page) === before + 1, `a new reply is one parse, a tool's output none: ${await parses(page) - before}`);
  check(await page.evaluate(() => window.kept.length > 300 && window.kept.every((element) => element.isConnected)), 'the elements of a text are left in place by a rendering after it');
  // An item's texts are parsed when it opens, and not again while it is read.
  await page.click('.r-nav [data-v="inbox"]'); await page.click('[data-key="p-tide/Q41"] >> button'); await settle(page);
  const opened = await parses(page);
  await page.evaluate(() => { const f = window.fixture; f.world.sessions[1].busy = !f.world.sessions[1].busy; f.live.emit(); f.live.emit(); });
  await page.click(draft); await page.keyboard.type('typing renders too'); await settle(page);
  check(await page.locator('.r-detail .r-md-flow').count() === 2 && opened > before + 1 && await parses(page) === opened, `an item's context and recommendation are parsed when it opens and not again: ${opened - before - 1}, then ${await parses(page) - opened}`);
  // What left the screen is not kept parsed: shown again, the session's texts are parsed again.
  await page.click('.r-nav [data-v="sessions"]'); await settle(page);
  check(await parses(page) === opened + shown + 1, `the texts of a session that was off screen are parsed when it returns: ${await parses(page) - opened} of ${shown + 1}`);
});

await scenario('Markdown: a rendering does not visit a rendered text that is still the same, and makes anew one whose message changed', 1280, 800, async (page, check) => {
  await openSession(page, 'csv-import');
  await say(page, 'route-1', 'The totals **match** to the cent.'); await say(page, 'route-1', 'The second reply is *as it was*.'); await settle(page);
  const replies = page.locator('.r-line-assistant .r-line-text'), first = replies.nth(-2), second = replies.nth(-1);
  // Written into the document behind the page's back: a rendering that visited these texts would write them back.
  for (const reply of [first, second]) await reply.locator('strong, em').evaluate((marked) => { marked.firstChild.nodeValue = 'changed in the document'; });
  await page.evaluate(() => { const f = window.fixture; f.world.sessions[1].busy = !f.world.sessions[1].busy; f.live.emit(); });
  await page.focus('textarea[data-draft="session"]'); await page.keyboard.type('a key'); await settle(page);
  check(await first.innerText() === 'The totals changed in the document to the cent.' && await second.innerText() === 'The second reply is changed in the document.', `after a snapshot and typing, both texts are as they were left: ${await first.innerText()} / ${await second.innerText()}`);
  // The first message's text changes in the world; the second stays.
  await page.evaluate(() => { const f = window.fixture; f.world.transcripts['route-1'].at(-2).text = 'The totals **differ** by 0.14.'; f.live.emit(); }); await settle(page);
  check(await first.innerText() === 'The totals differ by 0.14.' && await first.locator('strong').innerText() === 'differ', `a message whose text changed is shown anew: ${await first.innerText()}`);
  check(await second.innerText() === 'The second reply is changed in the document.', 'and the one beside it is still not visited');
});

await scenario('Markdown: a reader who scrolled back among rendered replies keeps their place and their selection while messages arrive', 1280, 800, async (page, check) => {
  const reply = (n) => `## Step ${n}\n\nDone **${n}** of *many*, see [the log](https://ok.example/log/${n}):\n\n- first \`item\`\n  - under it\n- [x] second\n\n\`\`\`sh\nmake step-${n}\n\`\`\`\n\n| step | rows |\n|---|--:|\n| ${n} | ${n * 12} |\n\n> Quoted ${n}.`;
  await openSession(page, 'csv-import');
  for (let n = 0; n < 200; n++) await say(page, 'route-1', n % 3 === 0 ? reply(n) : `Message ${n} of a long session.`);
  await settle(page);
  const lines = page.locator('.r-tail-list .r-line');
  check(await lines.count() === 200 && (await pane(page)).toEnd <= 1, 'a full tail is shown, at its end');
  await page.evaluate(() => { const p = document.querySelector('[data-tail]'); p.scrollTop = Math.round(p.scrollHeight / 2); });
  const key = await firstShown(page), at = await where(page, key), oldest = await lines.first().getAttribute('data-key');
  // The selection runs through a rendered reply that is on screen: its heading, list, code and table.
  const selected = await page.evaluate(() => {
    const pane = document.querySelector('[data-tail]'), edge = pane.getBoundingClientRect().top;
    const reply = [...pane.querySelectorAll('.r-line-text > .r-md-flow')].find((shown) => shown.querySelector('table') !== null && shown.getBoundingClientRect().top >= edge);
    window.getSelection().selectAllChildren(reply);
    window.selectedIn = reply.querySelector('td');
    return window.getSelection().toString();
  });
  for (let n = 0; n < 3; n++) { await say(page, 'route-1', reply(900 + n)); await settle(page); }
  check(await lines.count() === 200 && await lines.first().getAttribute('data-key') !== oldest, 'the oldest entries left');
  check(kept(await where(page, key), at), `the entry being read stays where it was (${px(at)} → ${px(await where(page, key))})`);
  check(selected.includes('make step-') && selected.includes('Quoted') && await page.evaluate(() => window.getSelection().toString()) === selected && await page.evaluate(() => window.selectedIn.isConnected && window.getSelection().containsNode(window.selectedIn, true)), 'a selected rendered text stays selected, in the elements it was selected in');
  for (let n = 0; n < 40; n++) await say(page, 'route-1', n % 2 === 0 ? reply(1000 + n) : `Arrival ${n} of many.`);
  await settle(page);
  check(kept(await where(page, key), at), `after many more arrivals it is still there (${px(at)} → ${px(await where(page, key))})`);
  await page.evaluate(() => { const p = document.querySelector('[data-tail]'); p.scrollTop = p.scrollHeight; });
  await say(page, 'route-1', reply(2000)); await settle(page);
  check((await pane(page)).toEnd <= 1, 'a reader at the end stays at the end when a rendered reply arrives');
});

// A text whose parts are each wider than a narrow pane: a table of five columns, a line of code, a word, an address.
const WIDE = [`Totals by option, in \`${'a_long_identifier_'.repeat(12)}\`, at https://ok.example/${'path/'.repeat(40)} and ${'W'.repeat(200)}.`, '',
  '| Option | File is imported | Prices changed unseen | Left to do | Risk |', '|---|---|--:|---|---|',
  '| 1. Reject the file | no | 0 | error report | the supplier sends it again, a day is lost |', '| 2. Keep the last row | yes | 8 | one warning per duplicate | a wrong price goes live |', '',
  '```ts', `  return round(lines.reduce((sum, line) => sum + line.net * (1 + line.vatRate), 0), 2); // ${'x'.repeat(300)}`, '```', '',
  `- [ ] ${'A task whose text wraps on any screen. '.repeat(5)}`, `  - **${'under-it-'.repeat(30)}**`, '', `> ${'A quote that wraps. '.repeat(12)}`, '', `#### ${'A heading that wraps. '.repeat(8)}`].join('\n');
// Where a rendered text stands: what of it is outside its own box or its pane, and how much its table and its code
// hold and show. What a table's own frame clips is not outside: the frame says whether a person can scroll it.
const stands = (page, selector) => page.locator(selector).last().evaluate((root) => {
  const out = [], box = root.getBoundingClientRect(), pane = root.closest('.r-pane'), frame = pane.getBoundingClientRect(), px = (value) => Math.round(value * 10) / 10;
  const beyond = (rect) => rect.width > 0 && (rect.left < box.left - 0.5 || rect.right > box.right + 0.5);
  const clipped = (element) => element.closest('.r-md-table table') !== null;
  if (box.left < frame.left - 0.5 || box.right > frame.right + 0.5 || pane.scrollWidth > pane.clientWidth) out.push(`the text ${px(box.left)}..${px(box.right)} leaves its pane ${px(frame.left)}..${px(frame.right)}`);
  for (const element of root.querySelectorAll('*')) if (!clipped(element) && beyond(element.getBoundingClientRect())) out.push(`${element.localName}.${element.className} leaves the text`);
  // Every word: a space may hang past the end of a line of code, a letter may not.
  const walker = document.createTreeWalker(root, NodeFilter.SHOW_TEXT);
  for (let node = walker.nextNode(); node !== null; node = walker.nextNode()) {
    if (clipped(node.parentElement)) continue;
    for (const word of node.nodeValue.matchAll(/\S+/g)) {
      const range = document.createRange(); range.setStart(node, word.index); range.setEnd(node, word.index + word[0].length);
      if ([...range.getClientRects()].some(beyond)) out.push(`"${word[0].slice(0, 24)}" in ${node.parentElement.localName} leaves the text`);
    }
  }
  const table = root.querySelector('.r-md-table'), code = root.querySelector('.r-md-code'), label = root.querySelector('.r-md-lang').getBoundingClientRect(), written = document.createRange();
  written.selectNodeContents(code.querySelector('code'));
  return { out, table: [table.scrollWidth, table.clientWidth], scrolls: getComputedStyle(table).overflowX, code: [code.scrollWidth, code.clientWidth], lines: Math.round(code.getBoundingClientRect().height / parseFloat(getComputedStyle(code).lineHeight)),
    covered: [...written.getClientRects()].some((rect) => rect.right > label.left && rect.left < label.right && rect.bottom > label.top + 1 && rect.top < label.bottom - 1) };
});
for (const [width, height] of [[320, 640], [390, 844], [1280, 800]]) {
  await scenario(`Markdown at ${width}: nothing of a rendered item text or reply leaves its pane; a table too wide scrolls inside itself, code and long words wrap`, width, height, async (page, check) => {
    const measured = async (selector, where) => {
      const found = await stands(page, selector), outside = [...found.out, ...await misplaced(page)];
      check(outside.length === 0, `${where}: ${outside.slice(0, 4).join('; ')}`);
      check(width > 720 ? found.table[0] <= found.table[1] : found.table[0] > found.table[1] && ['auto', 'scroll'].includes(found.scrolls), `${where}: the table ${width > 720 ? 'fits' : 'is wider than its frame, which the reader can scroll'}: it holds ${found.table[0]} in ${found.table[1]}, overflow ${found.scrolls}`);
      check(found.code[0] <= found.code[1] && found.lines > 1 && !found.covered, `${where}: the line of code wraps, clear of its label: ${found.code[0]} in ${found.code[1]}, ${found.lines} lines`);
      if (shots !== null) { await mkdir(shots, { recursive: true }); await page.screenshot({ path: join(shots, `markdown-${width}-${where}.png`) }); }
    };
    await page.evaluate((wide) => { const f = window.fixture, item = f.world.items[0]; item.context = wide; item.rev++; f.live.emit(); }, WIDE);
    await page.click('[data-key="p-tide/Q41"] >> button'); await settle(page);
    await measured('.r-detail .r-prose:not(.r-quote) > .r-md-flow', 'item');
    const back = page.locator('.r-detail-bar .r-back:visible');
    if (await back.count()) await back.click();
    await page.locator('.r-tabbar [data-v="sessions"], .r-nav [data-v="sessions"]').locator('visible=true').first().click();
    await page.click('.r-row-item:has-text("csv-import")');
    await say(page, 'route-1', WIDE); await settle(page);
    await measured('.r-line-assistant .r-line-text > .r-md-flow', 'reply');
  });
}

await scenario('Markdown on a narrow screen: inline code keeps its spaces and wraps, a list number too long to hang is written in its item, a task without text takes its line, a short row has its line whole, markers without end nest no deeper than emphasis goes', 320, 640, async (page, check) => {
  await page.click('.r-tabbar [data-v="sessions"]'); await page.click('.r-row-item:has-text("csv-import")'); await settle(page);
  const reply = async (source) => { await say(page, 'route-1', source); await settle(page); return page.locator('.r-line-assistant .r-line-text > .r-md-flow').last(); };
  // Every element of the reply, and every number written into an item, lies inside the reply.
  const inside = (shown) => shown.evaluate((root) => { const box = root.getBoundingClientRect(); return [...root.querySelectorAll('*')].filter((element) => element.closest('.r-md-table table') === null).every((element) => [...element.getClientRects()].every((rect) => rect.left >= box.left - 0.5 && rect.right <= box.right + 0.5)); });

  const spaced = await reply(`Match \`a  b\`, not \`a b\`.\n\n| code |\n|---|\n| \`a  b\` |\n| \`a b\` |\n\n\`${'two  spaces  '.repeat(30)}\``);
  const widths = await spaced.locator('code').evaluateAll((codes) => codes.map((code) => code.getBoundingClientRect().width));
  check(widths[0] > widths[1] + 2 && widths[2] > widths[3] + 2, `two spaces in inline code are wider than one, in a paragraph and in a table: ${widths.slice(0, 4).map((width) => width.toFixed(1))}`);
  check(await spaced.locator('code').last().evaluate((code) => code.getClientRects().length > 3) && await inside(spaced), 'a long inline code wraps inside the reply');

  const long = await reply('999999999. First step\n1000000000. is no item');
  check(await long.locator('ol.r-md-wide > li > .r-md-number').allInnerTexts().then((numbers) => numbers.join()) === '999999999.' && await inside(long), `the number is written whole inside its item: ${await long.locator('.r-md-number').allInnerTexts()}`);
  const numbered = await reply('998. a\n999. b\n\nThen:\n\n3. c\n   - [x] d');
  check(await numbered.locator('.r-md-number').count() === 0 && await numbered.locator('ol[start="998"], ol[start="3"]').count() === 2, 'numbers of up to three digits hang beside their items as list markers');
  const turned = await reply('999. a\n1000. [x] b\n      - c');
  check(await turned.locator('.r-md-number').allInnerTexts().then((numbers) => numbers.join()) === '999.,1000.' && await inside(turned) && await turned.locator('.r-md-body > .r-md-box').count() === 1, 'a list that reaches four digits writes all its numbers, a task among them with its box inside');
  check((await misplaced(page)).length === 0, `nothing leaves the page: ${await misplaced(page)}`);

  const tasks = await reply('- [x]\n- [ ] Pending');
  const boxes = await tasks.locator('.r-md-box').evaluateAll((found) => found.map((box) => { const rect = box.getBoundingClientRect(); return [rect.top, rect.bottom, box.hasAttribute('data-done')]; }));
  check(boxes.length === 2 && boxes[0][2] && !boxes[1][2] && boxes[0][1] <= boxes[1][0], `a task without text has its own line, its box above the next one: ${JSON.stringify(boxes)}`);

  const table = await reply('| a | b | c |\n|---|---|---|\n| only |\n| 1 | 2 | 3 | 4 |\n| last |');
  const rows = await table.locator('tr').evaluateAll((found) => found.map((row) => [row.cells.length, parseFloat(getComputedStyle(row).borderBottomWidth), Math.round(row.getBoundingClientRect().width - row.closest('table').getBoundingClientRect().width)]));
  check(JSON.stringify(rows) === JSON.stringify([[3, 1, 0], [1, 1, 0], [3, 1, 0], [1, 0, 0]]), `a row has the cells it supplies, three at most, and its line under all of the table; the last row has none: ${JSON.stringify(rows)}`);

  // One run of 60,000 markers on either side of a word, alone and as the text of a link.
  const run = `${'*'.repeat(60000)}x${'*'.repeat(60000)}`;
  for (const source of [run, `[${run}](https://ok.example)`]) {
    const deep = await reply(source);
    const depth = await deep.evaluate((root) => { let most = 0; for (const text of root.querySelectorAll('strong:not(:has(strong))')) { let at = 0; for (let up = text; up !== root; up = up.parentElement) at++; most = Math.max(most, at); } return [most, root.textContent.length, root.querySelectorAll('a[href="https://ok.example/"]').length]; });
    check(depth[0] > 0 && depth[0] <= 10 && depth[1] > 100000 && depth[2] === (source === run ? 0 : 1), `a reply of markers without end is shown, a few elements deep: ${depth}`);
  }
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
    // Opened, a long line wraps as well; so does a long name while it is written.
    for (const row of await page.locator('.r-line-aside button.r-line-row').all()) await row.evaluate((button) => button.click());
    await page.click('[data-act="rename-open"]'); await page.fill('input[data-draft="rename"]', 'a long name '.repeat(16)); await settle(page);
    const opened = await misplaced(page);
    check(await page.locator('.r-line-aside[data-open]').count() > 4 && opened.length === 0, `opened and renaming: ${opened.join('; ')}`);
    if (shots !== null) await page.screenshot({ path: join(shots, `view-${width}-session-open.png`) });
    // A session in a deep directory that takes no prompts, and one called by a long first prompt.
    for (const route of ['route-3', 'route-4']) {
      const back = page.locator('.r-s-head .r-back:visible');
      if (await back.count()) await back.click();
      await page.click(`.r-row-item[data-key="${route}"]`); await settle(page);
      const other = await misplaced(page);
      check(await page.locator('.r-s-title').isVisible() && other.length === 0, `${route}: ${other.join('; ')}`);
      if (shots !== null) await page.screenshot({ path: join(shots, `view-${width}-session-${route}.png`) });
    }
  });
}

await browser.close();
server.close();
console.log(failed === 0 ? 'all browser scenarios pass' : `${failed} scenario(s) failed`);
process.exit(failed === 0 ? 0 : 1);

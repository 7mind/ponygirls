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

// Run with an empty environment except for the pinned SDK and tools. Both the
// model and the inputs are synthetic; the browser, HTTP service and Pi are real.
import assert from 'node:assert/strict';
import { existsSync } from 'node:fs';
import { mkdir, writeFile } from 'node:fs/promises';
import { hostname, userInfo } from 'node:os';
import { join } from 'node:path';
import { setTimeout as sleep } from 'node:timers/promises';
import { chromium } from '../web/node_modules/playwright-core/index.mjs';
import { withDemo } from './server.mjs';
import { accepts, account, decode, encode, writes } from './wire.mjs';

const sdk = process.env.PI_MONOREPO_ROOT;
const extensions = process.env.PI_REINS_EXTENSIONS;
if (!sdk || !extensions || !process.env.PLAYWRIGHT_BROWSERS_PATH) throw new Error('Use nix develop .#reins');

async function startPi(root, base, secret) {
  const agentDir = join(root, 'agent'), cwd = join(root, 'project');
  await mkdir(agentDir);
  await mkdir(cwd);
  process.env.PI_CODING_AGENT_DIR = agentDir;
  process.env.PI_REINS_URL = base;
  process.env.PI_REINS_TOKEN_FILE = join(root, 'token');
  await writeFile(process.env.PI_REINS_TOKEN_FILE, secret, { mode: 0o600 });
  await writeFile(join(agentDir, 'reins.json'), JSON.stringify({ version: 1, inbox: true, prompts: true }));
  const pi = await import(join(sdk, 'dist/index.js'));
  const { createAssistantMessageEventStream } = await import(join(sdk, 'node_modules/@earendil-works/pi-ai/dist/index.js'));
  const { openInboxStore } = await import(join(extensions, 'ponygirls-inbox/src/backend.ts'));
  const settingsManager = pi.SettingsManager.inMemory({ compaction: { enabled: false }, retry: { enabled: false } });
  settingsManager.setProjectTrusted(true);
  const turns = [], errors = [];
  const runtime = await pi.createAgentSessionRuntime(async ({ sessionManager, sessionStartEvent }) => {
    const resourceLoader = new pi.DefaultResourceLoader({ cwd, agentDir, settingsManager, noSkills: true, noThemes: true, noContextFiles: true,
      additionalExtensionPaths: ['ponygirls-inbox', 'ponygirls-reins'].map(name => join(extensions, name, 'index.ts')) });
    await resourceLoader.reload();
    assert.deepEqual(resourceLoader.getExtensions().errors, []);
    const modelRuntime = await pi.ModelRuntime.create({ authPath: join(agentDir, 'auth.json'), modelsPath: null, refreshOnCreate: false });
    const cost = { input: 0, output: 0, cacheRead: 0, cacheWrite: 0 };
    modelRuntime.registerProvider('fixture', { baseUrl: 'http://fixture.invalid', apiKey: 'fixture-only', api: 'openai-completions',
      models: [{ id: 'local', name: 'Local', reasoning: false, input: ['text'], cost, contextWindow: 100000, maxTokens: 1000 }],
      streamSimple(model, context) {
        turns.push(structuredClone(context.messages));
        const stream = createAssistantMessageEventStream();
        queueMicrotask(() => {
          const message = { role: 'assistant', api: model.api, provider: model.provider, model: model.id, usage: { ...cost, totalTokens: 0, cost: { ...cost, total: 0 } },
            content: [{ type: 'text', text: 'synthetic response' }], stopReason: 'stop', timestamp: Date.now() };
          stream.push({ type: 'start', partial: message });
          stream.push({ type: 'done', reason: 'stop', message });
          stream.end();
        });
        return stream;
      },
    });
    const result = await pi.createAgentSession({ agentDir, cwd, sessionManager, sessionStartEvent, modelRuntime,
      model: modelRuntime.getModel('fixture', 'local'), thinkingLevel: 'off', settingsManager, resourceLoader, tools: ['inbox'] });
    return { ...result, services: { modelRuntime, agentDir, cwd }, diagnostics: [] };
  }, { agentDir, cwd, sessionManager: pi.SessionManager.inMemory(cwd) });
  const store = openInboxStore(join(agentDir, 'decisions', 'questions.sqlite'), process.env.PI_INBOX_POSTGRES_CONFIG);
  const bindings = { mode: 'tui', uiContext: { setWidget() {}, notify(_, level) { if (level === 'error') errors.push(level); } }, onError: e => errors.push(e.name) };
  runtime.setRebindSession(s => s.bindExtensions(bindings));
  return { runtime, store, cwd, bindings, errors, turns };
}

async function operator(browser, base, width) {
  const page = await browser.newPage({ viewport: { width, height: 844 } });
  page.setDefaultTimeout(10000);
  await page.route('**/*', route => route.request().url().startsWith(base + '/') ? route.continue() : route.abort());
  await page.goto(base);
  const form = page.locator('form[data-account-login]');
  await form.locator('[name=login]').fill('demo');
  await form.locator('[name=password]').fill('reins-demo-only');
  await form.locator('[type=submit]').click();
  await page.locator('[data-act=nav]:visible').first().waitFor();
  return page;
}

async function waitForTurn(session, turns, expected, text) {
  const deadline = Date.now() + 10000;
  while (turns.length < expected && Date.now() < deadline) await sleep(20);
  await session.waitForIdle();
  assert.equal(turns.length, expected);
  assert.ok(JSON.stringify(turns[expected - 1]).includes(text));
}

const exercise = backend => withDemo(async ({ root, base }) => {
  process.env.HOME = root;
  const browser = await chromium.launch({ headless: true });
  try {
    const phone = await operator(browser, base, 390);
    const headers = { origin: base, 'x-account-request': '1', 'sec-fetch-site': 'same-origin', ...accepts };
    const profile = await phone.request.get(base + account, { headers });
    assert.ok(profile.ok());
    const { user } = decode('GET', account, profile.status(), profile.headers()['content-type'], await profile.body());
    const path = account + '/tokens';
    const token = await phone.request.post(base + path, { headers: { ...headers, ...writes, 'x-account-actor': user.actor },
      data: Buffer.from(encode(path, { name: 'isolated-host', scopes: ['api'] })) });
    assert.ok(token.ok());
    const { secret } = decode('POST', path, token.status(), token.headers()['content-type'], await token.body());
    const { runtime, store, cwd, bindings, errors, turns } = await startPi(root, base, secret);
    try {
      const { session } = runtime;
      const question = store.ask(cwd, { sessionId: session.sessionId, toolCallId: 'fixture', question: 'Choose a direction', context: 'test only',
        options: ['Forward', 'Back'], recommended: [1], recommendation: 'Forward' });
      await session.bindExtensions(bindings);
      assert.deepEqual(errors, []);
      await phone.locator('[data-act=open-item]:visible').first().click();
      await phone.locator('[data-act=choose]').first().click();
      await phone.locator('[data-act=send][data-v=answer]:visible').click();
      await waitForTurn(session, turns, 1, question.options[0]);
      assert.equal(store.get(cwd, question.id).answer, question.options[0]);
      const desktop = await operator(browser, base, 1280);
      await desktop.locator('[data-act=nav][data-v=sessions]:visible').first().click();
      // The real session is listed by who runs it and where: this process, in a directory below its home.
      const row = desktop.locator('[data-act=open-session]:visible').first();
      await row.waitFor();
      assert.equal(await desktop.locator('.r-pane-list .r-group-head strong').innerText(), `${userInfo().username}@${hostname()}`);
      assert.equal(await row.locator('.r-path').getAttribute('title'), '~/project');
      await row.click();
      const prompt = 'Review the synthetic example.';
      await desktop.locator('textarea[data-draft=session]').fill(prompt);
      await desktop.locator('[data-act=prompt]').click();
      await waitForTurn(session, turns, 2, prompt);
      // The session's page shows what the real session wrote down: the prompt it took and the reply to it.
      await desktop.locator('.r-line-user .r-line-text', { hasText: prompt }).waitFor();
      await desktop.locator('.r-line-user + .r-line-assistant .r-line-text', { hasText: 'synthetic response' }).waitFor();
      assert.equal(await desktop.locator('.r-line-user .r-line-text', { hasText: prompt }).count(), 1);
      // The session has no name: it is called by its first prompt, which the answer to its question was not.
      const title = desktop.locator('.r-s-title'), listed = desktop.locator('.r-pane-list .r-sess-name');
      assert.equal(session.sessionManager.getSessionName(), undefined);
      await listed.filter({ hasText: prompt }).waitFor();
      // A name written in the browser is set by Pi itself; one set in Pi reaches the browser; an empty one takes it away.
      const name = async value => { await desktop.locator('[data-act=rename-open]').click(); await desktop.locator('input[data-draft=rename]').fill(value); await desktop.keyboard.press('Enter'); };
      await name('  from the browser ');
      await listed.filter({ hasText: /^from the browser$/ }).waitFor();
      assert.equal(session.sessionManager.getSessionName(), 'from the browser');
      assert.equal(await title.innerText(), 'from the browser');
      session.setSessionName('from pi');
      await listed.filter({ hasText: /^from pi$/ }).waitFor();
      await name('');
      await listed.filter({ hasText: prompt }).waitFor();
      assert.equal(session.sessionManager.getSessionName(), undefined);
      assert.deepEqual(errors, []);
      assert.equal(existsSync(join(root, 'agent', 'decisions', 'questions.sqlite')), backend === 'SQLite');
      console.log(`Reins: mobile answer → ${backend} and origin turn; desktop prompt → Pi provider → session page; name → Pi and back`);
    } finally { await runtime.dispose(); store.close(); }
  } finally { await browser.close(); }
});

// Neither leg can inherit a database supplied by the operator.
delete process.env.PI_INBOX_POSTGRES_CONFIG;
await exercise('SQLite');
const { ownedPostgres } = await import(join(extensions, 'ponygirls-inbox/tests/postgres-fixture.ts'));
const cluster = await ownedPostgres();
try {
  process.env.PI_INBOX_POSTGRES_CONFIG = cluster.create().path;
  await exercise('PostgreSQL');
} finally { cluster.stop(); }

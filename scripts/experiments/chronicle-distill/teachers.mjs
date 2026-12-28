// One tool-free completion per synthetic window via Pi's configured model providers.
import { execFileSync } from 'node:child_process';
import { createHash } from 'node:crypto';
import { mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';

const MODELS = new Map([
  ['astra', ['openai-codex', 'gpt-6.3-astra', 'medium']],
  ['sol', ['openai-codex', 'gpt-6.2-sol', 'medium']],
  ['deepseek', ['tokenfactory', 'deepseek-ai/DeepSeek-V4-Pro-0813', 'medium']],
  ['reference', ['tokenfactory', 'Qwen/Qwen3.8-27B', 'off']],
]);
const JUDGES = new Map([
  ['kimi', ['tokenfactory', 'moonshotai/Kimi-K3.1-Pro', 'medium']],
  ['glm', ['tokenfactory', 'zai-org/GLM-5.4', 'medium']],
]);
const MAX_DELTAS = 256 * 1024, MAX_TEXT = 64 * 1024, DEADLINE_MS = 180_000;
const PARALLEL = 4;
const sha = value => createHash('sha256').update(value).digest('hex');
const log = console.log;
for (const name of ['debug', 'info', 'log', 'warn', 'error', 'trace']) console[name] = () => {};

async function bind(backend, id, dir) {
  const root = process.env.PI_SUBAGENTS_SDK_ROOT;
  const sdk = await import(`${root}/dist/index.js`);
  const { AuthStorage } = await import(`${root}/dist/core/auth-storage.js`);
  const codex = backend === 'openai-codex';
  let provider;
  const signal = AbortSignal.timeout(30_000);
  const runtime = await sdk.ModelRuntime.create({ credentials: codex ? AuthStorage.create() : AuthStorage.inMemory(),
    modelsPath: null, allowModelNetwork: false, refreshOnCreate: false, signal });
  const registry = new sdk.ModelRegistry(runtime);
  if (codex) {
    provider = backend;
    await registry.refresh({ allowNetwork: false, providers: [provider], signal });
  } else {
    const pkg = process.env.PI_TOKEN_FACTORY_PACKAGE;
    const { name, version } = JSON.parse(readFileSync(join(pkg, 'package.json'), 'utf8'));
    // As in archive-policy-live.mjs, the pinned extension owns its registration and endpoint.
    const files = ['package.json', 'dist/index.js', 'dist/model-overrides.js'];
    const hash = sha(JSON.stringify(files.map(file => sha(readFileSync(join(pkg, file))))));
    if (name !== 'tokenfactory-pi' || version !== '0.3.0' ||
        hash !== '844d65e7ce5fdffee367a3919ba2b4d7e7e29d13185677772743e3ac94a16891') throw Error('provider package');
    const loader = new sdk.DefaultResourceLoader({ cwd: dir, agentDir: dir, settingsManager: sdk.SettingsManager.inMemory(),
      noExtensions: true, noSkills: true, noContextFiles: true, noPromptTemplates: true, noThemes: true,
      additionalExtensionPaths: [join(pkg, 'dist/index.js')] });
    await loader.reload();
    const { errors, runtime: registrations } = loader.getExtensions();
    const [factory] = registrations.pendingProviderRegistrations;
    if (errors.length || registrations.pendingProviderRegistrations.length !== 1 || !factory.name ||
        factory.config.api !== 'openai-completions' || new URL(factory.config.baseUrl).protocol !== 'https:') {
      throw Error('provider discovery');
    }
    provider = factory.name;
    runtime.registerProvider(provider, factory.config);
  }
  const model = registry.find(provider, id);
  if (model?.id !== id || model.provider !== provider || !registry.hasConfiguredAuth(model) ||
      (codex && new URL(model.baseUrl).origin !== 'https://chatgpt.com')) throw Error('model binding');
  return { registry, model, sdkVersion: JSON.parse(readFileSync(join(root, 'package.json'), 'utf8')).version };
}

async function label({ registry, model }, reasoning, request) {
  const controller = new AbortController();
  const signal = AbortSignal.any([controller.signal, AbortSignal.timeout(DEADLINE_MS)]);
  try {
    const stream = registry.streamSimple(model, { systemPrompt: request.system,
      messages: [{ role: 'user', content: request.payload, timestamp: Date.now() }] },
    { signal, reasoning, maxTokens: 8192, maxRetries: 0, transport: 'sse' });
    let bytes = 0;
    for await (const event of stream) {
      if (typeof event.delta === 'string') bytes += Buffer.byteLength(event.delta);
      if (bytes > MAX_DELTAS || event.type.startsWith('toolcall')) return { error: 'invalid-stream' };
    }
    const answer = await stream.result();
    if (answer.model !== model.id || answer.provider !== model.provider) return { error: 'model-change' };
    if (answer.stopReason !== 'stop') return { error: signal.aborted ? 'deadline' : `stop-${answer.stopReason}` };
    const text = answer.content.filter(block => block.type === 'text').map(block => block.text).join('');
    if (!text || Buffer.byteLength(text) > MAX_TEXT) return { error: 'response-size' };
    const { input, output, cacheRead } = answer.usage;
    return { text, usage: { input, output, cacheRead } };
  } catch {
    return { error: signal.aborted ? 'deadline' : 'provider' };
  } finally { controller.abort(); }
}

async function main() {
  const [arm, out, split, source] = process.argv.slice(2);
  const grading = new Map([['judge', []], ['judge-students', ['--students']],
    ['judge-paired', ['--paired']], ['judge-exam', ['--exam']]]);
  const review = grading.has(split);
  const models = review ? JUDGES : MODELS;
  const scripts = new Map([['pilot', './corpus.py'], ['paired', './corpus.py'],
    ['train', './training.py'], ['contrast', './contrast.py'], ['scenes', './scenes.py'],
    ['exam', './scenes.py'], ['grounded', './scenes.py']]);
  const reference = split === 'exam' && arm === 'reference';
  if (review) scripts.set(split, './judge.py');
  if (!models.has(arm) || !out || !scripts.has(split) || process.argv.length !== (review ? 6 : 5)) {
    throw Error('usage');
  }
  const [backend, id, reasoning] = models.get(arm);
  const file = fileURLToPath(new URL(scripts.get(split), import.meta.url));
  const args = review ? [file, source, '--requests', arm, ...grading.get(split)] : [file, '--requests'];
  if (split === 'paired') args.push('--paired');
  if (reference) args.push('--cases', out);
  else if (split === 'exam' || split === 'grounded') args.push(`--${split}`);
  const raw = execFileSync('python3', args, { encoding: 'utf8', maxBuffer: 8 * 1024 * 1024 });
  const requests = raw.trimEnd().split('\n').map(line => JSON.parse(line));
  if (!requests.length || requests.length > 512 || requests.some(r => Object.keys(r).sort().join() !== 'key,payload,system' ||
      sha(JSON.stringify([r.system, r.payload])) !== r.key || Buffer.byteLength(r.payload) > 160 * 1024)) throw Error('corpus');
  const dir = join(out, `${split}-${arm}`);
  mkdirSync(dir, { mode: 0o700 });
  const save = (name, data) => writeFileSync(join(dir, name), JSON.stringify(data) + '\n', { flag: 'wx', mode: 0o600 });
  const bound = await bind(backend, id, dir);
  const start = Date.now();
  save('run.json', { provider: bound.model.provider, id, reasoning, sdk: bound.sdkVersion, input: sha(raw), count: requests.length,
    started: new Date(start).toISOString(), parallel: PARALLEL });
  let next = 0, completed = 0, errors = 0;
  async function worker() {
    while (next < requests.length && errors < 4) {
      const request = requests[next++], before = Date.now();
      const result = await label(bound, reasoning, request);
      save(`${request.key}.json`, { key: request.key, model: id, elapsedMs: Date.now() - before, ...result });
      completed++;
      if (result.error) errors++;
      if (completed % 10 === 0 || result.error) log(new Date().toISOString(), arm, completed, errors, result.error ?? 'ok');
    }
  }
  await Promise.all(Array.from({ length: PARALLEL }, worker));
  save('end.json', { completed, errors, elapsedMs: Date.now() - start });
  if (errors || completed !== requests.length) process.exitCode = 1;
}
main().catch(() => { log('pilot setup or persistence failed; check arguments, catalog, credentials and fresh destination'); process.exitCode = 1; });

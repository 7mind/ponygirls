// historian_recall in real Pi: the loader, the runtime and the tool loop. What pi declares to the model follows the
// exposure the extension registers, and a model's call gets the answer with its first sentence.
import assert from 'node:assert/strict';
import test from 'node:test';
import { mkdirSync, writeFileSync } from 'node:fs';
import { join, resolve } from 'node:path';
import * as sdk from '@earendil-works/pi-coding-agent';
import { createAssistantMessageEventStream, getCurrentTools } from '@earendil-works/pi-ai';
import { resolveProject } from '../../ponygirls-inbox/src/project.ts';
import { RECALL_TOOL } from '../src/recall.ts';
import { JOURNAL_INTERPRETATION, journalDirectory, journalIn, scratch } from './recall-fixtures.mjs';

const usage = { input: 1, output: 1, cacheRead: 0, cacheWrite: 0, totalTokens: 2, cost: { input: 0, output: 0, cacheRead: 0, cacheWrite: 0, total: 0 } };
/** A real session in a project of its own. `prepare` runs before the session exists, with the agent directory and the project. */
async function fixture(t, prepare) {
  const directory = scratch(t, 'recall-host');
  const agentDir = join(directory, 'agent'), cwd = join(directory, 'project');
  mkdirSync(agentDir); mkdirSync(cwd);
  const prepared = prepare(agentDir, cwd);
  const previous = process.env.PI_CODING_AGENT_DIR; process.env.PI_CODING_AGENT_DIR = agentDir;
  const settings = sdk.SettingsManager.inMemory({ compaction: { enabled: false }, retry: { enabled: false } });
  const loader = new sdk.DefaultResourceLoader({ cwd, agentDir, settingsManager: settings,
    additionalExtensionPaths: [process.env.PI_HISTORIAN_EXTENSION ?? resolve(import.meta.dirname, '../index.ts')], noSkills: true, noThemes: true, noContextFiles: true, noPromptTemplates: true });
  await loader.reload(); assert.deepEqual(loader.getExtensions().errors, []);
  const runtime = await sdk.ModelRuntime.create({ authPath: join(agentDir, 'auth.json'), modelsPath: null, refreshOnCreate: false });
  const replies = [], declared = [], described = [];
  const scripted = { id: 'scripted', name: 'Scripted', reasoning: false, input: ['text'], cost: { input: 0, output: 0, cacheRead: 0, cacheWrite: 0 }, contextWindow: 100000, maxTokens: 8192 };
  const answering = content => (model, _context, options) => {
    const stream = createAssistantMessageEventStream();
    queueMicrotask(() => {
      const message = { role: 'assistant', content, api: model.api, provider: model.provider, model: model.id, usage,
        stopReason: options.signal.aborted ? 'aborted' : content.some(part => part.type === 'toolCall') ? 'toolUse' : 'stop', timestamp: Date.now() };
      stream.push({ type: 'start', partial: message }); stream.push({ type: 'done', reason: message.stopReason, message }); stream.end();
    });
    return stream;
  };
  // The session's model answers with the replies a test queued; the Historian's worker model writes nothing up.
  runtime.registerProvider('main', { api: 'openai-completions', apiKey: 'fixture-only', baseUrl: 'http://fixture.invalid', models: [scripted],
    streamSimple(model, context, options) {
      const tools = getCurrentTools(context.messages);
      declared.push(tools.map(tool => tool.name));
      described.push(...tools.filter(tool => tool.name === RECALL_TOOL));
      const reply = replies.shift(); assert.notEqual(reply, undefined, 'no unexpected inference');
      return answering(typeof reply === 'string' ? [{ type: 'text', text: reply }] : reply)(model, context, options);
    } });
  runtime.registerProvider('historian', { api: 'openai-completions', apiKey: 'fixture-only', baseUrl: 'http://fixture.invalid', models: [scripted],
    streamSimple: answering([{ type: 'text', text: 'NOTHING' }]) });
  const manager = sdk.SessionManager.create(cwd, join(directory, 'sessions'));
  const { session } = await sdk.createAgentSession({ cwd, agentDir, modelRuntime: runtime, model: runtime.getModel('main', 'scripted'), thinkingLevel: 'off',
    settingsManager: settings, resourceLoader: loader, sessionManager: manager, tools: ['read', RECALL_TOOL] });
  const errors = []; await session.bindExtensions({ mode: 'rpc', onError: error => errors.push(error) });
  t.after(async () => {
    await session.extensionRunner.emit({ type: 'session_shutdown', reason: 'quit' });
    await session.abort(); session.dispose();
    if (previous === undefined) delete process.env.PI_CODING_AGENT_DIR; else process.env.PI_CODING_AGENT_DIR = previous;
  });
  const result = id => manager.getBranch().find(entry => entry.type === 'message' && entry.message.role === 'toolResult' && entry.message.toolCallId === id).message;
  return { session, replies, declared, described, errors, result, prepared };
}
const call = (id, args) => ({ type: 'toolCall', name: RECALL_TOOL, id, arguments: args });

test('real Pi: a session of a project with a journal declares the tool, and a model\'s calls are answered with the first sentence', { timeout: 20000 }, async t => {
  const f = await fixture(t, (agentDir, cwd) => {
    const journal = journalIn(t, journalDirectory(agentDir, cwd), resolveProject(cwd));
    return journal.begin(crypto.randomUUID(), 'Gateway restart', ['The HTTPServer was restarted at noon', 'The restart cleared the queue']);
  });
  assert.ok(f.session.getActiveToolNames().includes(RECALL_TOOL));
  f.replies.push([call('words', { action: 'find', query: 'server restarted' }), call('literal', { action: 'find', mode: 'literal', query: 'cleared the queue', limit: 5 }),
    call('list', { action: 'list' }), call('absent', { action: 'read', episodeId: 'no-such-episode' }), call('unknown', { action: 'find', query: 'server', mode: 'semantic' })], 'Consulted the journal.');
  await f.session.prompt('What does the journal say about the gateway?');
  assert.ok(f.declared.every(names => names.includes(RECALL_TOOL)), 'the tool is declared to the model');
  const answer = id => {
    const message = f.result(id);
    assert.equal(message.isError, false, message.content[0].text);
    assert.ok(message.content[0].text.startsWith(`${JOURNAL_INTERPRETATION}\n`));
    return JSON.parse(message.content[0].text.slice(JOURNAL_INTERPRETATION.length + 1));
  };
  const words = answer('words');
  assert.deepEqual([words.mode, words.total, words.unindexed], ['words', 1, 0]);
  const episodeId = words.hits[0].episodeId;
  assert.match(episodeId, /^[1-9]\d*$/);
  assert.deepEqual(words.hits, [{ episodeId, title: 'Gateway restart', status: 'ongoing', revision: 1, matched: 'claim', claim: 1,
    section: 'observation', basis: 'observed', excerpt: 'The HTTPServer was restarted at noon', readOffset: 0 }]);
  assert.deepEqual(answer('literal').hits.map(hit => hit.claim), [2]);
  assert.deepEqual(answer('list').episodes.map(episode => episode.episodeId), [episodeId]);
  await f.session.reload();
  f.replies.push([call('short', { action: 'read', episodeId, offset: answer('literal').hits[0].readOffset }),
    call('legacy', { action: 'read', episodeId: f.prepared.episodeId })], 'Read the episode.');
  await f.session.prompt('Read both versions.');
  assert.ok(answer('short').text.startsWith(answer('legacy').text.slice(answer('literal').hits[0].readOffset)));
  assert.ok(answer('short').text.includes(answer('literal').hits[0].excerpt));
  assert.ok(!answer('short').text.includes(f.prepared.owner));
  assert.equal(f.result('short').details.episodeId, episodeId);
  assert.equal(answer('legacy').episodeId, episodeId);
  const absent = f.result('absent');
  assert.equal(absent.isError, true);
  assert.ok(absent.content[0].text.includes(`${JOURNAL_INTERPRETATION}\nread refused: this project's journal has no episode of that episodeId`), absent.content[0].text);
  const unknown = f.result('unknown');
  assert.equal(unknown.isError, true);
  assert.match(unknown.content[0].text, /find mode must be one of: words, literal/);
  assert.deepEqual(f.errors, []);
});

test('real Pi: without a journal the tool is declared only while Historian is on', { timeout: 20000 }, async t => {
  const f = await fixture(t, () => null);
  const turn = async () => { f.replies.push('Done.'); await f.session.prompt('Continue'); return f.declared.at(-1).includes(RECALL_TOOL); };
  assert.equal(f.session.getActiveToolNames().includes(RECALL_TOOL), false);
  assert.equal(await turn(), false, 'off, no journal: not declared');
  await f.session.prompt('/historian model historian scripted off');
  await f.session.prompt('/historian on');
  assert.equal(f.session.getActiveToolNames().includes(RECALL_TOOL), true);
  assert.equal(await turn(), true, 'on: declared');
  await f.session.prompt('/historian off');
  assert.equal(f.session.getActiveToolNames().includes(RECALL_TOOL), false);
  assert.equal(await turn(), false, 'off again, and the journal has no episode: withdrawn');
  assert.deepEqual(f.errors, []);
});

test('real Pi: with the host\'s settings for an embedding service the model reads of the mode hybrid; no request is made for that', { timeout: 20000 }, async t => {
  const f = await fixture(t, (agentDir, cwd) => {
    // A declared identity, as Home Manager writes it; nothing listens at the address, and nothing is asked.
    writeFileSync(join(agentDir, 'search-defaults.json'), JSON.stringify({ version: 1, embedding: {
      operationUrl: 'http://127.0.0.1:9/v1/embeddings', credentialFile: join(agentDir, 'no-such-credential'), manifestUrl: null,
      model: 'fixture/model', revision: 'r1', dimensions: 64, sendDimensions: false, queryPrefix: 'query: ', documentPrefix: 'document: ', normalization: 'cosine',
      deadlineMs: 1000, maxBatch: 16, maxInputBytes: 16384, maxRequestBytes: 1048576, maxResponseBytes: 1048576 } }));
    const journal = journalIn(t, journalDirectory(agentDir, cwd), resolveProject(cwd));
    return journal.begin('an-earlier-session', 'Gateway restart', ['The HTTPServer was restarted at noon']);
  });
  f.replies.push([call('words', { action: 'find', query: 'restarted' })], 'Consulted the journal.');
  await f.session.prompt('What does the journal say about the gateway?');
  assert.ok(f.described.length > 0);
  for (const tool of f.described) {
    assert.match(tool.description, / With mode=hybrid, find instead ranks the titles and claims by meaning as well as by words, /);
    assert.equal(tool.parameters.properties.mode.description, 'find: words (default), literal or hybrid');
  }
  assert.equal(f.result('words').isError, false);
  assert.deepEqual(f.errors, []);
});

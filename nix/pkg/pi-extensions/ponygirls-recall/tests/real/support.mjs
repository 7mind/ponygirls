// What the recording scripts share. Each script starts one service's own server from this repository on a database
// that the wrapper `with-service-postgres` made for this run, puts controlled content, and calls the service's tools
// in a real Pi session, as recall's nested calls reach them. Nothing here names a deployed service or reads a
// credential: every token is made here, for a server that lives as long as the script.
import assert from 'node:assert/strict';
import { execFileSync, spawn } from 'node:child_process';
import { createHash, randomBytes } from 'node:crypto';
import { mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { createServer as createHttpServer } from 'node:http';
import { createServer } from 'node:net';
import { join, relative, resolve } from 'node:path';
import * as sdk from '@earendil-works/pi-coding-agent';
import { outcomeOf } from '../../src/tool.ts';
import { realSession } from '../fixtures.mjs';

const REPOSITORY = resolve(import.meta.dirname, '../../../../../..');
export const FIXTURES = resolve(import.meta.dirname, '../fixtures');
/** How long a server has to say that it is ready, and a tool call of the session to end. */
const READY_MS = 120_000;
const POLL_MS = 100;

/** The steps that undo what a script made, run in reverse order by `finish`. */
const cleanups = [];
/** Stands for a test's context where a fixture wants one to register its cleanup with. */
export const lifetime = { after: cleanup => { cleanups.push(cleanup); } };
export async function finish() {
  let failure = null;
  for (const cleanup of cleanups.reverse()) {
    try { await cleanup(); } catch (error) { failure = error; }
  }
  if (failure !== null) throw failure;
}

/** A private directory under the user's runtime directory, removed when the script ends. */
export function scratch(name) {
  const runtime = process.env.XDG_RUNTIME_DIR;
  assert.ok(runtime !== undefined && runtime !== '', 'the recording keeps its files under XDG_RUNTIME_DIR');
  const directory = mkdtempSync(join(runtime, `recall-real-${name}-`));
  cleanups.push(() => rmSync(directory, { recursive: true, force: true }));
  return directory;
}

/** The database of a service in the cluster that `with-service-postgres` made for this run: its JDBC URL, user, password file and limits. */
export function ownedDatabase(service) {
  const given = process.env[`PONYGIRLS_TEST_DATABASE_${service.toUpperCase()}`];
  assert.ok(given !== undefined, 'run through tests/real/record.sh: the database is the owned fixture cluster, never another');
  return JSON.parse(given);
}

/** The executable of a service's server, as `record.sh` built it from this repository. */
export function serverExecutable(service) {
  const given = process.env[`RECALL_REAL_${service.toUpperCase()}_SERVER`];
  assert.ok(given !== undefined, `run through tests/real/record.sh, which builds the ${service} server`);
  return given;
}

export async function freePort() {
  const server = createServer();
  await new Promise(done => server.listen(0, '127.0.0.1', done));
  const { port } = server.address();
  await new Promise(done => server.close(done));
  return port;
}

/** A token for a server of this run, and the digest that the server's configuration names. */
export function newToken() {
  const token = randomBytes(32).toString('base64url');
  return { token, sha256: createHash('sha256').update(token).digest('hex') };
}

export function writePrivate(path, text) {
  writeFileSync(path, text, { mode: 0o600 });
  return path;
}

async function until(what, check) {
  const deadline = performance.now() + READY_MS;
  for (;;) {
    const value = await check();
    if (value !== null) return value;
    assert.ok(performance.now() < deadline, `did not happen within ${READY_MS} ms: ${what}`);
    await new Promise(done => setTimeout(done, POLL_MS));
  }
}
export { until };

/**
 * Starts a server and waits for `ready` to appear in its output. It is stopped when the script ends; its output is
 * kept for a failure's report and never printed otherwise.
 */
export async function startServer(name, command, args, ready, environment = {}) {
  let output = '';
  const child = spawn(command, args, { stdio: ['ignore', 'pipe', 'pipe'], env: { ...process.env, ...environment } });
  let exited = null;
  child.on('exit', (code, signal) => { exited = { code, signal }; });
  for (const stream of [child.stdout, child.stderr]) stream.on('data', chunk => { output += chunk; });
  cleanups.push(async () => {
    if (exited !== null) return;
    child.kill('SIGTERM');
    await until(`${name} ends`, () => exited);
  });
  try {
    await until(`${name} is ready`, () => {
      assert.equal(exited, null, `${name} ended before it was ready`);
      return ready.test(output) ? true : null;
    });
  } catch (error) {
    throw new Error(`${error.message}\n${output.slice(-4000)}`);
  }
  return { output: () => output };
}

/**
 * An embedding service for one run, as the services' own suites stand one up: it answers `route` with the vector that
 * `vectorOf` gives for each input text. No model takes part.
 */
export async function embeddingStub(route, vectorOf) {
  const server = createHttpServer(async (request, response) => {
    const body = [];
    for await (const chunk of request) body.push(chunk);
    if (request.method !== 'POST' || request.url !== route) { response.writeHead(404); response.end(); return; }
    const { input } = JSON.parse(Buffer.concat(body).toString());
    response.setHeader('Content-Type', 'application/json');
    response.end(JSON.stringify({ data: input.map((text, index) => ({ index, embedding: vectorOf(text) })) }));
  });
  await new Promise(done => server.listen(0, '127.0.0.1', done));
  cleanups.push(() => new Promise(done => { server.close(done); server.closeAllConnections(); }));
  return `http://127.0.0.1:${server.address().port}${route}`;
}

/**
 * The commit of the checkout and whether it has changes that are not committed: what a fixture says it was made at.
 * The fixture files themselves do not count: a run rewrites them one after another.
 */
export function checkoutIdentity() {
  const git = args => execFileSync('git', ['-C', REPOSITORY, ...args], { encoding: 'utf8' }).trim();
  return { commit: git(['rev-parse', 'HEAD']), dirty: git(['status', '--porcelain', '--', '.', `:(exclude)${relative(REPOSITORY, FIXTURES)}`]) !== '' };
}

/**
 * A real Pi session with recall, pi's own MCP support and the extensions named, whose scripted model calls what the
 * script tells it to. `prepare(agentDir, cwd)` writes the session's configuration before pi reads it. `call` runs
 * one tool from inside another tool, through `ctx.executeTool`, and gives the outcome as recall's adapters get it;
 * `recall` is one call of the tool by the model.
 */
export async function piSession({ extensions = [], prepare, sessionsIn }) {
  let calls = 0, api = null;
  const recorder = pi => { api = pi; pi.registerTool({
    name: 'record_call', label: 'Record', description: 'Runs one tool from inside a tool and returns its outcome.',
    parameters: { type: 'object', properties: { tool: { type: 'string' }, args: { type: 'object' } }, required: ['tool', 'args'] },
    // As recall says of itself: pi then waits for the MCP servers a call may reach.
    reachesTools: () => 'all',
    async execute(_id, params, _signal, _onUpdate, ctx) {
      const began = performance.now();
      const outcome = outcomeOf(await ctx.executeTool(params.tool, params.args));
      return { content: [{ type: 'text', text: 'recorded' }], details: { outcome, ms: Math.round(performance.now() - began) } };
    },
  }); };
  const f = await realSession(lifetime, { extensions: ['ponygirls-recall', ...extensions], beside: [sdk.createMcpExtension(), recorder], prepare, ...(sessionsIn === undefined ? {} : { sessionsIn }) });
  const turn = async (name, args) => {
    const [message] = await f.turn([{ id: `call-${calls++}`, name, arguments: args }]);
    return message;
  };
  return {
    ...f,
    /** The tools of these names as the session has them registered now: what the core gives a source's `plan`. */
    registered: names => names.flatMap(name => api.getAllTools().filter(tool => tool.name === name).map(({ parameters }) => ({ name, parameters }))),
    async call(tool, args) {
      const message = await turn('record_call', { tool, args });
      assert.equal(message.isError, false, message.content[0].text);
      return message.details.outcome;
    },
    /** As `call`, with how long the nested call took, in milliseconds: `{ outcome, ms }`. */
    async timed(tool, args) {
      const message = await turn('record_call', { tool, args });
      assert.equal(message.isError, false, message.content[0].text);
      return message.details;
    },
    /** Every tool of these names as the session has it registered now, with its exposure. */
    exposed: names => api.getAllTools().filter(tool => names.includes(tool.name)).map(({ name, exposure }) => ({ name, exposure })),
    async recall(args) {
      const message = await turn('recall', args);
      assert.equal(message.isError, false, message.content[0].text);
      // An answer with a source under its tool's guard has that source's text in a block of its own.
      return message.content.map(part => part.text).join('');
    },
  };
}

/** The session's project as the cases name it: a repository of this name, in this directory. */
export const projectOf = (name, directory) => ({ directory, repository: { kind: 'named', name } });

/**
 * Records the cases of one source: for each, the call its adapter plans, the outcome of that call against the real
 * tool, and the outcome of the read call of every hit the adapter reads from it. `cases` are `{name, query}` with a
 * query as the core puts it to the source; a case with `direct` puts that call to the tool instead, one that the
 * adapter does not make, to record how the tool refuses it.
 */
export async function recordCases(source, cases, session) {
  const recorded = [];
  for (const { name, query, direct } of cases) {
    const plan = direct === undefined ? source.plan(query, session.registered(source.tools)) : { kind: 'call', call: direct };
    assert.equal(plan.kind, 'call', `${name}: the adapter plans a call`);
    const outcome = await session.call(plan.call.tool, plan.call.args);
    const reading = source.read(outcome, query);
    const reads = [];
    if (reading.kind === 'hits') {
      // A hit without a read call has none to record.
      for (const hit of reading.hits) reads.push(hit.read === null ? null : { call: hit.read, outcome: await session.call(hit.read.tool, hit.read.args) });
    }
    recorded.push({ name, query, call: plan.call, outcome, reads });
  }
  return recorded;
}

/**
 * Writes a fixture file: where its answers came from, and the cases. `registered` are the source's tools as the
 * session had them when the cases were planned, for a source whose plan reads them; an empty list for any other.
 */
export function writeFixture(service, server, cases, registered) {
  const fixture = { service, recorded: { ...checkoutIdentity(), at: new Date().toISOString(), server, by: `tests/real/${service}.mjs` }, ...(registered.length === 0 ? {} : { registered }), cases };
  writeFileSync(join(FIXTURES, `${service}.json`), `${JSON.stringify(fixture, null, 1)}\n`);
}

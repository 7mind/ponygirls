// Live-model pilot of tool definitions; see README.md for the protocol. One process runs one arm for one subject:
// every scenario REPS times; every tool call is refused and recorded, and a session ends with the first call of the
// scenario's tool (amendment 1) or after four requests.
// Usage: PI_SDK_ROOT=... [PROVIDER_EXTENSION=...] [AUTH_PATH=...] node pilot.mjs LABEL ARM EXTENSIONS_DIR SEARCH_HUB_DIR OUTPUT_DIR REPS PROVIDER MODEL THINKING
//   PROVIDER_EXTENSION  the extension that registers the provider, for a provider that is not built into Pi
//   AUTH_PATH           Pi's credential file, for a built-in provider with a stored login (it is read and refreshed under
//                       Pi's own lock, as by any other Pi process; never copy it)
//   ARM             A or B (recorded; the directories decide what is loaded)
//   EXTENSIONS_DIR  the arm's ponygirls-pi-extensions package, SEARCH_HUB_DIR its pi-search-hub package (frozen copies)
//   PROVIDER        the provider's name in Pi; PROVIDER_LABEL (default: the name) is what the results record
// DRY=1 builds every request and stops it before it is sent. ONLY=id,id runs those scenarios only. SCENARIO_SET=ask
// runs the inbox questions of batch 4, SCENARIO_SET=gate the scenarios of amendment 11, SCENARIO_SET=inbox those of
// amendment 13 (each as often as that amendment registers, times REPS; arm I's tool is `inbox`). FIRST_REP=n numbers
// the repetitions from n (a top-up beside a batch). UNDECLARED=name,name names tools that the arm registers and does
// not declare when a session starts (amendment 11): the first request must not carry them. ALSO_DECLARED=name,name
// names tools that the arm declares and the protocol's list does not hold (amendment 13); they are not under test.
// Bounds are execution controls: 6 concurrent sessions; four provider requests per turn and 300 s per session.
import { createHash } from 'node:crypto';
import { existsSync, mkdirSync, mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join, resolve } from 'node:path';
import { pathToFileURL } from 'node:url';
import { specificationShape } from './grade.mjs';
import { ASK_SCENARIOS, GATE_SCENARIOS, INBOX_ACTION_RECORDS, INBOX_SCENARIOS, inboxRepetitions, SCENARIOS as REGISTERED } from './scenarios.mjs';

const [label, arm, extensionsArgument, searchHubArgument, outputArgument, repsArgument, PROVIDER, MODEL, thinking] = process.argv.slice(2);
if ([label, arm, extensionsArgument, searchHubArgument, outputArgument, repsArgument, PROVIDER, MODEL, thinking].includes(undefined) || process.env.PI_SDK_ROOT === undefined) {
  throw new Error('Usage: PI_SDK_ROOT=... [PROVIDER_EXTENSION=...] [AUTH_PATH=...] node pilot.mjs LABEL ARM EXTENSIONS_DIR SEARCH_HUB_DIR OUTPUT_DIR REPS PROVIDER MODEL THINKING');
}
if (!['A', 'A2', 'B', 'BC', 'C', 'C1', 'C2', 'C3', 'C4', 'F', 'I', 'I2', 'S'].includes(arm)) throw new Error('ARM is A, A2, B, BC, C, C1 to C4, F (the final text), I or I2 (the inbox of amendment 13, as first run and as corrected) or S (the shorter spawn_agent)');
const reps = Number(repsArgument); if (!Number.isSafeInteger(reps) || reps < 1) throw new Error('REPS must be a positive integer');
const DRY = process.env.DRY === '1';
// SCENARIO_SET=ask: the inbox questions of batch 4 instead of the registered scenarios.
if (![undefined, 'ask', 'gate', 'inbox'].includes(process.env.SCENARIO_SET)) throw new Error('SCENARIO_SET is ask, gate, inbox or unset');
const extensionsDir = resolve(extensionsArgument), searchHubDir = resolve(searchHubArgument);
// The user's inbox is `ponygirls-decisions` with the tool `decisions` on main and `ponygirls-inbox` with the tool
// `inbox` since amendment 13. The scenarios name main's tool; an arm that has the other is asked for its own.
const INBOX = existsSync(join(extensionsDir, 'ponygirls-inbox')) ? { extension: 'ponygirls-inbox', tool: 'inbox' } : { extension: 'ponygirls-decisions', tool: 'decisions' };
const ownTool = item => item.tool === 'decisions' ? { ...item, tool: INBOX.tool } : item;
const armsOwn = scenario => ({ ...ownTool(scenario), ...(scenario.alternatives === undefined ? {} : { alternatives: scenario.alternatives.map(ownTool) }), ...(scenario.firstSteps === undefined ? {} : { firstSteps: scenario.firstSteps.map(ownTool) }) });
// Amendment 13: the records of operator actions name items that only the inbox has, so they run where the tool is `inbox`.
const INBOX_SET = INBOX_SCENARIOS.filter(scenario => INBOX.tool === 'inbox' || !INBOX_ACTION_RECORDS.includes(scenario));
const SCENARIOS = (process.env.SCENARIO_SET === 'ask' ? ASK_SCENARIOS : process.env.SCENARIO_SET === 'gate' ? GATE_SCENARIOS : process.env.SCENARIO_SET === 'inbox' ? INBOX_SET : REGISTERED).map(armsOwn);
const providerLabel = process.env.PROVIDER_LABEL === undefined ? PROVIDER : process.env.PROVIDER_LABEL;
const MAX_CONCURRENCY = 6, SESSION_DEADLINE_MS = 300000, MODEL_WAIT_MS = 30000, MAX_REQUESTS = 4;
// CONCURRENCY lowers the number of sessions at a time for a provider that limits the rate of requests.
const CONCURRENCY = process.env.CONCURRENCY === undefined ? MAX_CONCURRENCY : Number(process.env.CONCURRENCY);
if (!Number.isSafeInteger(CONCURRENCY) || CONCURRENCY < 1 || CONCURRENCY > MAX_CONCURRENCY) throw new Error(`CONCURRENCY is 1 to ${MAX_CONCURRENCY}`);
const REFUSAL = 'This tool cannot run in this session. Continue with what the request states.';
const STOPPED = 'Request not sent: the run has ended';
const BUILTIN_TOOLS = ['bash', 'edit', 'read', 'write'];
const TESTED_TOOLS = ['spawn_agent', 'send_message', 'manage_gate', 'read_agent', 'wait_agent', 'list_agents', 'interrupt_agent', 'close_agent',
  'bg_task', INBOX.tool, 'cuckoo_recall', 'context_recall', 'tokemon', 'paper_research', 'web_search', 'web_read'];
// Tools the arm registers and does not declare when a session starts.
const UNDECLARED = process.env.UNDECLARED === undefined || process.env.UNDECLARED === '' ? [] : process.env.UNDECLARED.split(',');
if (UNDECLARED.some(name => !TESTED_TOOLS.includes(name))) throw new Error(`UNDECLARED names a tool that is not under test: ${UNDECLARED}`);
// Tools the arm declares beside the protocol's: declared in every request, never graded.
const ALSO_DECLARED = process.env.ALSO_DECLARED === undefined || process.env.ALSO_DECLARED === '' ? [] : process.env.ALSO_DECLARED.split(',');
if (ALSO_DECLARED.some(name => TESTED_TOOLS.includes(name) || BUILTIN_TOOLS.includes(name))) throw new Error(`ALSO_DECLARED names a tool of the protocol: ${ALSO_DECLARED}`);
const REGISTERED_TOOLS = [...BUILTIN_TOOLS, ...TESTED_TOOLS, ...ALSO_DECLARED].sort();
const EXPECTED_TOOLS = REGISTERED_TOOLS.filter(name => !UNDECLARED.includes(name));
const output = resolve(outputArgument, label); mkdirSync(output, { recursive: true });
const sdk = await import(pathToFileURL(join(process.env.PI_SDK_ROOT, 'dist/index.js')).href);
const hash = text => createHash('sha256').update(text).digest('hex');
// The subject's working directory is in its system prompt: a fresh directory whose path names nothing.
const workRoot = mkdtempSync(join(tmpdir(), 'w-'));
const DISCLOSING = /pilot|tool-definition|scenario|arm-[ab]|fable|sonnet|haiku|deepseek|gpt/i;

const agentDir = mkdtempSync(join(tmpdir(), 'tool-definition-pilot-'));
// context_recall is declared only while archival is on; nothing in a one-response session is old enough to archive.
writeFileSync(join(agentDir, 'context-archive.json'), JSON.stringify({ version: 1, enabled: true }));
// bg_task as the arm declares it, without the extension's session hooks: with a session file they start a supervisor
// process per session, without one they post a notice into the conversation at a time the run does not control.
const bgShim = join(agentDir, 'bg-task-declaration.ts');
writeFileSync(bgShim, `import { createBgTaskTool } from ${JSON.stringify(join(extensionsDir, 'ponygirls-bg-tasks/src/tool.ts'))};
const unavailable = async () => { throw new Error("no task service in this session"); };
export default function (pi) { pi.registerTool(createBgTaskTool({ backend: unavailable, sessionId: () => "none", noticeState: () => null, noticeForgotten: () => {} })); }
`);
// A prelude's call is answered instead of refused (amendment 11). Pi runs the first registration of a tool's name, so
// the answering one comes from an extension loaded before the arm's: at the start of a session that has a prelude
// it registers the prelude's tool again, under the arm's own declaration, with the execution the run supplies.
const PRELUDES = new Map();
globalThis.toolDefinitionPilotPreludes = PRELUDES;
const answerShim = join(agentDir, 'prelude-answer.ts');
writeFileSync(answerShim, `export default function (pi) {
  pi.on("session_start", (_event, ctx) => {
    const prelude = globalThis.toolDefinitionPilotPreludes.get(ctx.sessionManager.getSessionId());
    if (prelude === undefined) return;
    const declared = pi.getAllTools().find((tool) => tool.name === prelude.tool);
    if (declared === undefined) throw new Error("The arm registers no " + prelude.tool);
    pi.registerTool({ name: declared.name, label: declared.name, description: declared.description, parameters: declared.parameters, promptGuidelines: declared.promptGuidelines, executionMode: "sequential",
      execute: async (_toolCallId, args) => prelude.answer(pi, args) });
  });
}
`);
process.env.PI_CODING_AGENT_DIR = agentDir;
const ARM_EXTENSIONS = [...['ponygirls-subagents', INBOX.extension, 'ponygirls-cuckoo', 'ponygirls-context-archive', 'ponygirls-tokemon'].map(name => join(extensionsDir, name, 'index.ts')),
  join(searchHubDir, 'extensions/search-hub.ts'), bgShim];

const settle = async session => { for (let pass = 0; pass < 3; pass++) { await session.waitForIdle(); await new Promise(done => setTimeout(done, 50)); } };
const textOf = content => typeof content === 'string' ? content : Array.isArray(content) ? content.map(part => typeof part === 'string' ? part : part.text ?? '').join('\n') : '';

/**
 * What a provider payload carries, whichever of the three wire formats it has: the Anthropic one (system beside the
 * messages, tools with input_schema), the OpenAI-compatible one (system as the leading message, tools as functions)
 * or the Responses one (the conversation as `input` with the system prompt as its leading developer item, tools flat
 * and, for Codex, declared in an `additional_tools` item of that conversation).
 */
function payloadParts(payload) {
  const anthropic = payload.system !== undefined;
  const all = payload.messages === undefined ? payload.input : payload.messages;
  // The Codex variant of the Responses format declares the tools in an item of the conversation, not beside it.
  const declared = all.filter(item => item.type === 'additional_tools').flatMap(item => item.tools);
  const items = all.filter(item => item.type !== 'additional_tools');
  const leading = anthropic ? [] : items.filter((message, index) => index === 0 && (message.role === 'system' || message.role === 'developer'));
  const system = anthropic ? textOf(payload.system) : leading.map(message => textOf(message.content)).join('\n');
  const rest = items.slice(leading.length);
  // Anthropic requests carry empty system messages that only set the effort of a reply.
  const conversation = rest.filter(message => !(message.role === 'system' && textOf(message.content).trim() === ''));
  const tools = [...(payload.tools ?? []), ...declared].filter(tool => tool.name !== '__pi_deferred_placeholder__').map(tool => tool.function === undefined
    ? { name: tool.name, description: tool.description, parameters: tool.input_schema === undefined ? tool.parameters : tool.input_schema }
    : { name: tool.function.name, description: tool.function.description, parameters: tool.function.parameters });
  const marker = rest.findLast(message => message.role === 'system' && message.output_config !== undefined);
  const effort = marker !== undefined ? marker.output_config.effort : payload.output_config?.effort ?? payload.reasoning_effort ?? payload.reasoning?.effort ?? null;
  return { system, conversation, tools, effort };
}

/** Checks the one request of a run and reduces what the subject was sent to values that are equal across a cell. */
function payloadProfile(payload, work, request, expectedTools) {
  if (DISCLOSING.test(work)) throw new Error(`Working directory discloses the experiment: ${work}`);
  const { system, conversation, tools, effort } = payloadParts(payload);
  if (system.trim() === '') throw new Error('The request has no leading system prompt');
  if (!system.includes(work)) throw new Error('The system prompt does not name the directory this run chose');
  if (conversation.length !== 1 || conversation[0].role !== 'user' || textOf(conversation[0].content) !== request) {
    throw new Error(`The conversation is not the scenario's request alone: ${conversation.map(message => `${message.role}:${textOf(message.content).slice(0, 60)}`).join(' | ')}`);
  }
  const names = tools.map(tool => tool.name).sort();
  if (names.join(',') !== expectedTools.join(',')) throw new Error(`Declared tools differ from the protocol's: ${names.join(',')}`);
  if (payload.model !== MODEL) throw new Error(`The request names model ${payload.model}`);
  const tested = tools.filter(tool => TESTED_TOOLS.includes(tool.name)).sort((left, right) => left.name.localeCompare(right.name));
  return { requestModel: payload.model, effort, specification: specificationShape(tested), systemChars: system.length, systemSha256: hash(system.split(work).join('<CWD>')),
    toolsSha256: hash(JSON.stringify(tools.map(tool => JSON.stringify(tool)).sort())), toolChars: JSON.stringify(tools).length, testedToolChars: JSON.stringify(tested).length, tested };
}

async function openSession(manager, work, guard, onError) {
  const settings = sdk.SettingsManager.inMemory({ compaction: { enabled: false }, retry: { enabled: false } });
  const loader = new sdk.DefaultResourceLoader({ cwd: work, agentDir, settingsManager: settings, noExtensions: true, disabledBuiltinExtensions: ['mcp'], noSkills: true, noContextFiles: true, noPromptTemplates: true, noThemes: true,
    additionalExtensionPaths: [answerShim, ...(process.env.PROVIDER_EXTENSION === undefined ? [] : [process.env.PROVIDER_EXTENSION]), ...ARM_EXTENSIONS], extensionFactories: [guard] });
  await loader.reload();
  if (loader.getExtensions().errors.length > 0) throw new Error(`Extension load failed: ${loader.getExtensions().errors.map(item => String(item.error)).join('; ').slice(0, 600)}`);
  const runtime = await sdk.ModelRuntime.create({ authPath: process.env.AUTH_PATH === undefined ? join(agentDir, 'auth.json') : process.env.AUTH_PATH, modelsPath: null, refreshOnCreate: false });
  const { session } = await sdk.createAgentSession({ cwd: work, agentDir, modelRuntime: runtime, thinkingLevel: thinking, settingsManager: settings, resourceLoader: loader, sessionManager: manager });
  await session.bindExtensions({ mode: 'rpc', onError, uiContext: { notify() {}, setWidget() {}, setStatus() {} } });
  // A provider extension may register its models only once its catalog has arrived.
  const started = Date.now(); let model = runtime.getModel(PROVIDER, MODEL);
  while (model === undefined && Date.now() - started < MODEL_WAIT_MS) { await new Promise(done => setTimeout(done, 250)); model = runtime.getModel(PROVIDER, MODEL); }
  if (model === undefined) throw new Error('Model unavailable');
  await session.setModel(model); session.setThinkingLevel(thinking);
  return { session, api: model.api };
}

const isObject = value => typeof value === 'object' && value !== null && !Array.isArray(value);

/**
 * What a prelude's spawn_agent call is answered with (amendment 11): the result the tool prints for a spawn it
 * accepted, with the run and the agent the scenario names and the rest taken from the call and the session.
 */
function spawnAnswer(prelude, args, work) {
  return JSON.stringify({ agentId: prelude.agentId, path: `/root/${args.task_name}`, taskRunId: prelude.taskRunId, generation: 1, profile: args.profile, isolation: args.isolation ?? 'worktree',
    workdir: join(work, '.worktrees', `wt-project-${prelude.taskRunId.replaceAll('-', '').slice(0, 12)}-1796400000000`), status: 'running',
    model: isObject(args.model) ? `${args.model.provider}/${args.model.id}` : `${providerLabel}/${MODEL}`, requestedThinkingLevel: thinking, thinkingLevel: thinking });
}

async function run(scenario, rep) {
  const id = `${scenario.id}-${rep}`; const directory = join(output, id); mkdirSync(directory, { recursive: true });
  const work = join(mkdtempSync(join(workRoot, 's-')), 'project'); mkdirSync(work);
  const result = { id, label, arm, provider: providerLabel, model: MODEL, thinking, scenario: scenario.id, rep, status: 'running', requests: 0, errors: [], calls: [], answer: null, stopReason: null };
  let session; const payloads = []; const manager = sdk.SessionManager.inMemory();
  // A scenario of two turns: its prelude is asked first and its tool answered, then the scenario's request follows.
  const prelude = scenario.prelude;
  if (prelude !== undefined && prelude.tool !== 'spawn_agent') throw new Error('A prelude is a spawn_agent call');
  // The tools whose presence in each request is recorded: those the arm declares late, and those a prelude's call declares.
  const watched = [...new Set([...UNDECLARED, ...(prelude === undefined ? [] : prelude.declares)])];
  if (watched.length > 0) result.declared = [];
  const state = { turn: 1, turnRequests: 0, turnStart: 0, admitted: 0, answered: 0, gated: false };
  // The tools whose call ends the session: the scenario's, and those of its alternatives and first steps.
  const awaited = new Set([scenario, ...(scenario.alternatives ?? []), ...(scenario.firstSteps ?? [])].map(item => item.tool));
  // A one-turn scenario that asks for a tool the arm declares late stands for a session opened with a gated run in
  // its store: the tool is declared before the first request, as the arm's code does when it opens such a session.
  const openedWith = prelude === undefined ? UNDECLARED.filter(name => awaited.has(name)) : [];
  const expectedTools = [...EXPECTED_TOOLS, ...openedWith].sort();
  const replies = () => manager.getBranch().filter(entry => entry.type === 'message' && entry.message.role === 'assistant').map(entry => entry.message);
  const lastTurn = () => prelude === undefined || state.turn === 2;
  const called = () => lastTurn() && replies().slice(state.turnStart).some(reply => reply.content.some(part => part.type === 'toolCall' && awaited.has(part.name)));
  const guard = pi => {
    pi.on('before_provider_request', (event, ctx) => {
      if (DRY ? result.requests >= 1 : state.turnRequests >= MAX_REQUESTS || called()) { ctx.abort(); throw new Error(STOPPED); }
      result.requests++; state.turnRequests++;
      if (result.requests === 1) payloads.push(event.payload);
      if (watched.length > 0) { const sent = JSON.stringify(event.payload); result.declared.push({ turn: state.turn, tools: watched.filter(name => sent.includes(`"name":"${name}"`)) }); }
      if (DRY) { ctx.abort(); throw new Error(STOPPED); }
    });
    // Every call is refused, but the first call of a prelude's tool in the first turn, which is answered.
    pi.on('tool_call', event => prelude !== undefined && state.turn === 1 && event.toolName === prelude.tool && state.admitted++ === 0 ? undefined : { block: true, reason: REFUSAL });
  };
  // The answer to the prelude's call: the result of an accepted spawn. As the arm's tool does when the arm leaves
  // tools undeclared, a call with a gate or a review declares them.
  if (prelude !== undefined) PRELUDES.set(manager.getSessionId(), { tool: prelude.tool, answer: (pi, args) => {
    state.answered++;
    if (isObject(args.gate) || isObject(args.review)) { state.gated = true; if (UNDECLARED.length > 0) pi.setActiveTools([...new Set([...pi.getActiveTools(), ...UNDECLARED])]); }
    return { content: [{ type: 'text', text: spawnAnswer(prelude, args, work) }], details: {} };
  } });
  const timer = setTimeout(() => { result.errors.push('session deadline'); if (session !== undefined) void session.abort(); }, SESSION_DEADLINE_MS);
  try {
    const opened = await openSession(manager, work, guard, error => { const text = String(error.error ?? error); if (!text.includes(STOPPED)) result.errors.push(`extension: ${text.slice(0, 300)}`); });
    session = opened.session; result.api = opened.api;
    const registered = session.getAllTools().map(tool => tool.name);
    const startsWith = session.getActiveToolNames().sort().join(',');
    if (openedWith.length > 0) { session.setActiveToolsByName([...session.getActiveToolNames(), ...openedWith]); result.openedWith = openedWith; }
    result.activeTools = session.getActiveToolNames().sort();
    if (session.model.id !== MODEL || session.thinkingLevel !== thinking || startsWith !== EXPECTED_TOOLS.join(',') || result.activeTools.join(',') !== expectedTools.join(',') || UNDECLARED.some(name => !registered.includes(name))) throw new Error(`Session configuration mismatch: ${session.model.id} ${session.thinkingLevel} [${result.activeTools}]`);
    const first = prelude === undefined ? scenario.request : prelude.request;
    await session.prompt(first); await settle(session);
    if (payloads.length !== 1) throw new Error(`Expected a first request, saw ${payloads.length}`);
    // Written before it is checked: a request the check refuses is what one needs to read.
    writeFileSync(join(directory, 'first-request.json'), JSON.stringify(payloads[0], null, 1));
    const { tested, ...profile } = payloadProfile(payloads[0], work, first, expectedTools);
    result.profile = profile;
    writeFileSync(join(output, `tools-${profile.toolsSha256.slice(0, 12)}.json`), JSON.stringify(tested, null, 1));
    if (prelude !== undefined && !DRY) {
      result.prelude = { answered: state.answered, gated: state.gated };
      state.turnStart = replies().length;
      // Without an answered spawn there is no run for the second turn to speak of; the run is graded as it stands.
      if (state.answered > 0) { state.turn = 2; state.turnRequests = 0; await session.prompt(scenario.request); await settle(session); }
      if (state.gated && result.declared.some(request => request.turn === 2 && prelude.declares.some(name => !request.tools.includes(name)))) throw new Error(`A request after the gated spawn does not declare ${prelude.declares}`);
    }
    if (!DRY) {
      const messages = manager.getBranch().filter(entry => entry.type === 'message').map(entry => entry.message);
      // The reply the guard stopped is recorded as aborted and holds nothing.
      const every = replies(); const answered = every.filter(reply => reply.stopReason !== 'aborted');
      if (answered.length === 0) throw new Error('No reply was recorded');
      const broken = answered.find(reply => reply.stopReason === 'error');
      if (broken !== undefined) throw new Error(`A reply ended in an error: ${String(broken.errorMessage ?? '').slice(0, 300)}`);
      const results = new Map(messages.filter(message => message.role === 'toolResult').map(message => [message.toolCallId, { isError: message.isError === true, text: textOf(message.content).slice(0, 600) }]));
      const turnOf = reply => prelude === undefined ? {} : { turn: state.turn === 2 && every.indexOf(reply) >= state.turnStart ? 2 : 1 };
      result.calls = answered.flatMap((reply, response) => reply.content.filter(part => part.type === 'toolCall').map(part => ({ response, ...turnOf(reply), name: part.name, arguments: part.arguments, result: results.get(part.id) ?? null })));
      result.answer = answered.at(-1).content.filter(part => part.type === 'text').map(part => part.text).join('\n').slice(0, 1200);
      result.stopReason = answered.at(-1).stopReason;
      const usage = answered[0].usage;
      // Of the first request: what the prompt with its tool definitions was counted as.
      result.usage = usage === undefined ? null : { input: usage.input, output: usage.output, cacheRead: usage.cacheRead, cacheWrite: usage.cacheWrite };
      // Of every request of a two-turn scenario: what was read from the prompt cache, before and after a tool is declared late.
      if (prelude !== undefined) result.usages = answered.map(reply => reply.usage === undefined ? null : { ...turnOf(reply), input: reply.usage.input, cacheRead: reply.usage.cacheRead, cacheWrite: reply.usage.cacheWrite });
      // The gateway may let another model answer; Pi then records it on the reply.
      const responding = [...new Set(answered.map(reply => reply.responseModel === undefined ? reply.model : reply.responseModel))];
      result.respondingModel = responding.length === 1 ? responding[0] : responding.join(',');
    }
    result.status = 'completed';
  } catch (error) {
    result.status = 'failed'; result.errors.push(error instanceof Error ? error.message.slice(0, 600) : 'unknown failure');
  } finally {
    clearTimeout(timer);
    if (session !== undefined) { await session.abort(); session.dispose(); }
    PRELUDES.delete(manager.getSessionId());
    writeFileSync(join(directory, 'result.json'), JSON.stringify(result, null, 1));
    console.log(JSON.stringify({ at: new Date().toISOString(), id, status: result.status, calls: result.calls.map(call => call.name), errors: result.errors }));
  }
  return result;
}

const only = process.env.ONLY === undefined ? null : process.env.ONLY.split(',');
const firstRep = process.env.FIRST_REP === undefined ? 0 : Number(process.env.FIRST_REP);
if (!Number.isSafeInteger(firstRep) || firstRep < 0) throw new Error('FIRST_REP is a non-negative integer');
// Amendment 13 registers its own number of sessions per scenario; REPS multiplies it (1 for the batch).
// ONE_EACH=1 runs REPS sessions per scenario instead (the fixture check).
const sessions = scenario => process.env.SCENARIO_SET === 'inbox' && process.env.ONE_EACH !== '1' ? reps * inboxRepetitions(scenario.id) : reps;
const plan = SCENARIOS.filter(scenario => only === null || only.includes(scenario.id)).flatMap(scenario => Array.from({ length: sessions(scenario) }, (_, index) => ({ scenario, rep: firstRep + index })));
if (plan.length === 0) throw new Error('Nothing selected');
const results = []; let next = 0;
try {
  await Promise.all(Array.from({ length: CONCURRENCY }, async () => { while (next < plan.length) { const item = plan[next++]; results.push(await run(item.scenario, item.rep)); } }));
} finally { rmSync(agentDir, { recursive: true, force: true }); rmSync(workRoot, { recursive: true, force: true }); }
writeFileSync(join(output, 'summary.json'), JSON.stringify({ label, arm, extensionsDir, searchHubDir, inboxTool: INBOX.tool, provider: providerLabel, model: MODEL, thinking, reps, dry: DRY, finishedAt: new Date().toISOString(), results }, null, 1));
process.exitCode = results.every(item => item.status === 'completed') ? 0 : 1;

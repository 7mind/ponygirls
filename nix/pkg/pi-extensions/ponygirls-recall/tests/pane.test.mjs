// The pane /recall: what it shows of the sources is what a call of recall would find, what it shows of the calls is
// what the tool recorded, no key of it changes anything, and nothing of it runs before the command is given.
import assert from 'node:assert/strict';
import test from 'node:test';
import { execFile } from 'node:child_process';
import { EventEmitter } from 'node:events';
import { mkdirSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { inspect } from 'node:util';
import { PLAIN_THEME, PONY_CHANNEL, collectPonyEntries } from '@ponygirls/pi-ui';
import { registerRecallWith } from '../index.ts';
import { DEFAULT_BOUNDS, presence, recall } from '../src/call.ts';
import { recallPaneModel, recallText } from '../src/pane.ts';
import { registerRecallPane, toolsNow } from '../src/pane-command.ts';
import { SOURCES } from '../src/sources.ts';
import { NO_CALLS, RecallStatistics } from '../src/statistics.ts';
import { recallTool } from '../src/tool.ts';
import { ARCHIVE_TOOL } from '../src/archive.ts';
import { HISTORIAN_TOOL } from '../src/historian.ts';
import { EXTENSION_NAMES, NEVER, Random, archivableHistory, archive, hitsOf, manualTimers, plainQuery, realSession, scratch, scriptedHost, scriptedSource, settled } from './fixtures.mjs';

const QUERY = 'UNIQUE_QUERY_MARKER';
const SECRET_REASON = 'SECRET_REASON_MARKER';
const DAY = 1_800_000_000_000;
const TAB = '\t', SHIFT_TAB = '\x1b[Z', ESCAPE = '\x1b', LEGEND = '?';
const KEYS = { matches: (data, action) => action === 'tui.select.cancel' && data === ESCAPE };
/** How long a test waits for what must happen at once, before it fails instead of waiting. */
const PROMPT_MILLISECONDS = 10_000;

/** Waits for `promise`, and fails where it does not settle: a pane that was closed and whose command has not ended. */
async function ended(promise, what) {
  let timer;
  const late = new Promise(resolve => { timer = setTimeout(resolve, PROMPT_MILLISECONDS, 'late'); });
  try { assert.notEqual(await Promise.race([promise, late]), 'late', what); } finally { clearTimeout(timer); }
}

/**
 * The extension on a scripted pi in the terminal interface. `tools` maps a tool's name to `{exposure, active, answer}`
 * and may be changed by a test at any time; `used` lists every member of pi that the extension reached for, in order;
 * any member that is not scripted here throws. `panes` are the panes pi was asked to show, `written` what was put on the
 * process output.
 */
function harness(sources, tools) {
  const timers = manualTimers();
  const statistics = new RecallStatistics(sources.map(source => source.id));
  const used = [], registered = [], commands = new Map(), handlers = new Map(), notices = [], panes = [], written = [];
  const bus = new EventEmitter();
  const failure = { getAllTools: null };
  const scripted = {
    registerTool: tool => { registered.push(tool); },
    registerCommand: (name, command) => { commands.set(name, command); },
    on: (event, handler) => {
      const set = handlers.get(event) ?? new Set();
      set.add(handler); handlers.set(event, set);
      return () => { set.delete(handler); if (set.size === 0) handlers.delete(event); };
    },
    events: { on: (channel, handler) => { bus.on(channel, handler); return () => bus.off(channel, handler); }, emit: (channel, data) => bus.emit(channel, data) },
    getAllTools: () => {
      if (failure.getAllTools !== null) throw failure.getAllTools;
      return Object.entries(tools).map(([name, tool]) => ({ name, exposure: tool.exposure ?? 'direct', description: `the tool ${name}`, parameters: {}, sourceInfo: {} }));
    },
    getActiveTools: () => Object.entries(tools).filter(([, tool]) => tool.active !== false).map(([name]) => name),
  };
  const pi = new Proxy(scripted, { get(target, name) {
    if (!(name in target)) throw new Error(`the extension reached for pi.${String(name)}`);
    used.push(name);
    return target[name];
  } });
  // As the extension registers itself, with the process output put aside (`registerRecallWith` is tried where registering is).
  const parts = { sources, timers, bounds: DEFAULT_BOUNDS, statistics, project: directory => ({ directory, repository: { kind: 'unknown', reason: 'a scripted session' } }) };
  pi.registerTool(recallTool(pi, parts));
  registerRecallPane(pi, parts, text => written.push(text));
  const ui = {
    notify: (message, level) => notices.push({ message, level }),
    // As pi shows a custom component: the factory is called at once, one that throws shows nothing, and a closed pane is disposed.
    custom: factory => new Promise((resolve, reject) => {
      const record = { closed: false, component: null };
      const done = () => {
        if (record.closed) return;
        record.closed = true; resolve();
        if (record.component !== null && record.component.dispose !== undefined) record.component.dispose();
      };
      try { record.component = factory({ terminal: { rows: 40 }, requestRender() {} }, PLAIN_THEME, KEYS, done); panes.push(record); } catch (error) { reject(error); }
    }),
  };
  const ctx = { mode: 'tui', hasUI: true, ui };
  const tool = registered[0];
  const h = {
    timers, statistics, used, registered, commands, handlers, notices, panes, written, bus, failure, ctx, tools, sources, pi: scripted,
    /** One call of the tool, as pi makes it: a nested call goes to the scripted tool of its name. */
    call: params => tool.execute('call', params, undefined, undefined, { executeTool: async (name, args, options) => {
      const outcome = await tools[name].answer(args, options.signal);
      return typeof outcome === 'string' ? { isError: false, result: { content: [{ type: 'text', text: outcome }] } } : { isError: true, result: { content: [{ type: 'text', text: outcome.error }] } };
    } }),
    command: (context = ctx) => commands.get('recall').handler('', context),
    /** Gives the command and answers the pane it opened, which pi has by then. */
    open: () => {
      const before = panes.length;
      const showing = h.command();
      assert.equal(panes.length, before + 1, '/recall opens one pane');
      return { showing, record: panes.at(-1), pane: panes.at(-1).component };
    },
    emit: (event) => { for (const handler of [...(handlers.get(event) ?? [])]) handler({ type: event }, ctx); },
    subscriptions: () => [...handlers].map(([event, set]) => [event, set.size]),
  };
  return h;
}
const lines = (pane, width = 160) => pane.render(width).map(line => line.trimEnd());
/** The rows of the table that a pane draws, each as its cells: a cell ends where two blanks follow. */
function table(pane, width = 160) {
  const drawn = lines(pane, width);
  const header = drawn.findIndex(line => line.startsWith('  SOURCE'));
  assert.notEqual(header, -1, drawn.join('\n'));
  const cells = line => line.trim().split(/ {2,}/);
  const rows = [];
  for (const line of drawn.slice(header + 1)) { if (!/^ {2}\S/.test(line) || line.includes(': ') || line.startsWith('  No ') || line.startsWith('  hidden at')) break; rows.push(cells(line)); }
  return { columns: cells(drawn[header]), rows };
}
const direct = answer => ({ exposure: 'direct', active: true, answer });
const emptyAnswer = async () => '{"total":0,"hits":[]}';

test('registering adds the command and the entry of the overview, and nothing of the pane runs before one of them is asked', async () => {
  const sources = [scriptedSource('steady'), scriptedSource('moody')];
  const h = harness(sources, { steady_tool: direct(async () => hitsOf('steady', 1)), moody_tool: direct(emptyAnswer) });
  assert.deepEqual(h.used, ['registerTool', 'registerCommand', 'events'], 'what registering asks of pi: the tool, the command, one listener on the bus');
  assert.deepEqual([[...h.commands.keys()], h.bus.eventNames(), h.bus.listenerCount(PONY_CHANNEL)], [['recall'], [PONY_CHANNEL], 1]);
  assert.deepEqual([h.subscriptions(), h.timers.waiting(), h.panes.length, h.notices.length], [[], 0, 0, 0], 'no handler of an event, no timer, no pane, nothing said');
  // A session that calls the tool and never gives the command: the call reads the tools, as before; nothing else is asked.
  h.used.length = 0;
  await h.call({ query: QUERY });
  assert.deepEqual(h.used, ['getAllTools', 'getActiveTools']);
  assert.deepEqual([h.subscriptions(), h.timers.waiting(), h.panes.length, h.notices.length], [[], 0, 0, 0]);
});

/** The cases of one tool: what pi says of it, the pane's word, and whether a call asks the source. */
const TOOL_STATES = [
  { name: 'direct and active', tool: { exposure: 'direct', active: true }, now: 'available', exposure: 'direct', reason: null },
  { name: 'deferred', tool: { exposure: 'deferred', active: false }, now: 'available', exposure: 'deferred', reason: null },
  { name: 'codemode', tool: { exposure: 'codemode', active: false }, now: 'available', exposure: 'codemode', reason: null },
  { name: 'direct and not active', tool: { exposure: 'direct', active: false }, now: 'inactive', exposure: 'direct',
    reason: 'its tool one_tool is registered but not active in this session, so no tool can call it' },
  { name: 'hidden', tool: { exposure: 'hidden', active: false }, now: 'hidden', exposure: 'hidden', reason: 'its tool one_tool is withdrawn: one offers it while it is switched on' },
  { name: 'model-only', tool: { exposure: 'model-only', active: true }, now: 'unavailable', exposure: 'model-only',
    reason: 'its tool one_tool is declared to the model only, so no tool can call it' },
  { name: 'not registered', tool: null, now: 'not installed', exposure: '·', reason: 'its tool one_tool is not registered in this session' },
];

test('a row says each state of its tool for exactly that state, with the reason in the words of the call\'s answer', async () => {
  for (const state of TOOL_STATES) {
    const tools = state.tool === null ? {} : { one_tool: { ...state.tool, answer: emptyAnswer } };
    const h = harness([scriptedSource('one')], tools);
    const { pane, showing } = h.open();
    assert.deepEqual(table(pane), { columns: ['SOURCE', 'TOOL', 'EXPOSURE', 'NOW'], rows: [['Title of one', 'one_tool', state.exposure, state.now]] }, state.name);
    const drawn = lines(pane);
    assert.equal(drawn.includes(`  Title of one: ${state.reason}`), state.reason !== null, state.name);
    assert.equal(drawn.filter(line => line.startsWith('  Title of one: ')).length, state.reason === null ? 0 : 1, state.name);
    assert.ok(drawn[0].includes(state.now === 'available' ? '1 of 1 installed source available' : state.now === 'not installed' ? 'no source installed' : '0 of 1 installed source available'), drawn[0]);
    // What the call says of the same session: the same status, and the very reason.
    const [result] = await recall([scriptedSource('one')], plainQuery(), scriptedHost(tools), manualTimers(), DEFAULT_BOUNDS, NEVER);
    assert.equal(result.status, state.now === 'available' ? 'empty' : state.now === 'not installed' ? 'not-installed' : 'unavailable', state.name);
    assert.equal('reason' in result ? result.reason : null, state.reason, state.name);
    pane.handleInput(ESCAPE); await ended(showing, 'the command ends');
  }
});

test('a tool of an MCP server that is not registered is said in the call\'s own words, whatever they are, and a source of two tools names the one that is turned down', async () => {
  const remote = scriptedSource('docs', { tools: ['mcp__docs__search'], place: 'remote', plan: query => ({ kind: 'call', call: { tool: 'mcp__docs__search', args: { ...query } }, searched: 'the docs' }) });
  const pair = scriptedSource('pair', { tools: ['pair_find', 'pair_read'], plan: query => ({ kind: 'call', call: { tool: 'pair_find', args: { ...query } }, searched: 'the pair' }) });
  const tools = { pair_find: direct(emptyAnswer), pair_read: { exposure: 'hidden', active: false, answer: emptyAnswer } };
  const h = harness([remote, pair], tools);
  const { pane, showing } = h.open();
  const results = await recall([remote, pair], plainQuery(), scriptedHost(tools), manualTimers(), DEFAULT_BOUNDS, NEVER);
  assert.deepEqual(results.map(result => result.status), ['not-installed', 'unavailable']);
  assert.deepEqual(table(pane).rows, [['Title of docs', 'mcp__docs__search', '·', 'not installed'], ['Title of pair', 'pair_find, pair_read', 'direct, hidden', 'hidden']]);
  const drawn = lines(pane);
  // Whatever the length of the call's words, they are there whole: a long reason wraps.
  for (const result of results) assert.ok(drawn.join(' ').replace(/\s+/g, ' ').includes(` ${result.title}: ${result.reason}`), result.reason);
  assert.equal(results[1].reason, 'its tool pair_read is withdrawn: pair offers it while it is switched on');
  // The words are the call's: a call that words the absence otherwise is followed, not restated.
  assert.equal(presence(remote, { registered: [], active: new Set() }).reason, results[0].reason);
  pane.handleInput(ESCAPE); await ended(showing, 'the command ends');
});

test('for generated sets of registered tools the pane and a call judge every source alike', async () => {
  const random = new Random(20261206);
  const exposures = ['direct', 'model-only', 'codemode', 'deferred', 'hidden'];
  const seen = new Set();
  for (let round = 0; round < 300; round++) {
    const sources = Array.from({ length: 1 + random.below(4) }, (_unused, index) => {
      const names = Array.from({ length: 1 + random.below(2) }, (_none, at) => `s${index}_tool${at}`);
      return scriptedSource(`s${index}`, { tools: names, plan: query => ({ kind: 'call', call: { tool: names[0], args: { ...query } }, searched: `s${index}` }) });
    });
    const tools = {};
    for (const source of sources) for (const name of source.tools) {
      if (random.below(5) === 0) continue;
      tools[name] = { exposure: random.pick(exposures), active: random.below(3) > 0, answer: emptyAnswer };
    }
    const host = scriptedHost(tools);
    const model = recallPaneModel(sources, { registered: host.registered(), active: new Set(host.active()) }, new RecallStatistics(sources.map(source => source.id)).snapshot(), 0);
    const results = await recall(sources, plainQuery(), host, manualTimers(), DEFAULT_BOUNDS, NEVER);
    const called = new Set(host.calls.map(call => call.tool));
    sources.forEach((source, index) => {
      const row = model.sources[index], result = results[index];
      const name = `round ${round}, ${source.id}: ${JSON.stringify(source.tools.map(tool => tools[tool] === undefined ? null : [tools[tool].exposure, tools[tool].active]))}`;
      seen.add(row.now);
      if (row.now === 'available') {
        assert.equal(result.status, 'empty', name);
        assert.equal(called.has(source.tools[0]), true, name);
        assert.equal(row.reason, null, name);
      } else {
        assert.equal(result.status, row.now === 'not installed' ? 'not-installed' : 'unavailable', name);
        assert.equal(result.reason, row.reason, name);
        assert.equal(called.has(source.tools[0]), false, name);
        // The one word goes with the reason's kind.
        assert.equal(row.now, result.reason.includes('is not registered') ? 'not installed' : result.reason.includes('is withdrawn') ? 'hidden'
          : result.reason.includes('registered but not active') ? 'inactive' : 'unavailable', name);
      }
      assert.deepEqual(row.tools, source.tools.map(tool => ({ name: tool, exposure: tools[tool] === undefined ? null : tools[tool].exposure })), name);
    });
  }
  assert.deepEqual([...seen].sort(), ['available', 'hidden', 'inactive', 'not installed', 'unavailable'], 'every state was generated');
});

/** Five scripted sources and the calls that bring each of them to every outcome it can have. */
async function sessionOfCalls() {
  let failing = false, slow = false;
  const sources = [
    scriptedSource('steady'),
    scriptedSource('moody'),
    scriptedSource('slow'),
    scriptedSource('plain', { abilities: { modes: { lexical: 'own-lexical', semantic: null, hybrid: null, literal: null }, project: true, dates: false, longestQuery: null } }),
    scriptedSource('hidden'),
    scriptedSource('absent'),
  ];
  const h = harness(sources, {
    steady_tool: direct(async () => { await h.timers.advance(400); return hitsOf('steady', 2, 9); }),
    moody_tool: direct(async () => failing ? { error: `${SECRET_REASON} about ${QUERY}` } : '{"total":0,"hits":[]}'),
    slow_tool: direct(async (_args, signal) => {
      if (!slow) return hitsOf('slow', 1);
      await new Promise(resolve => signal.addEventListener('abort', resolve, { once: true }));
      return hitsOf('slow', 1);
    }),
    plain_tool: direct(async () => hitsOf('plain', 3)),
    hidden_tool: { exposure: 'hidden', active: false, answer: emptyAnswer },
  });
  h.timers.dayOffset = DAY;
  // Three calls of everything, the second with a failure, then one that the source `plain` cannot apply, then one in which `slow` runs into its bound.
  await h.call({ query: QUERY });
  failing = true; await h.call({ query: QUERY }); failing = false;
  await h.call({ query: QUERY });
  await h.call({ query: QUERY, mode: 'semantic' });
  slow = true;
  const last = h.call({ query: QUERY, sources: ['slow', 'moody'] });
  await h.timers.advance(DEFAULT_BOUNDS.localSourceMs);
  await last;
  return h;
}

test('the Stats tab shows what the tool recorded: every column of every row after calls with each outcome', async () => {
  const h = await sessionOfCalls();
  // Two minutes and a little pass on the clock that stamped the calls.
  h.timers.time += 125_000;
  const recorded = h.statistics.snapshot();
  const { pane, showing } = h.open();
  pane.handleInput(TAB);
  const shown = table(pane);
  assert.deepEqual(shown.columns, ['SOURCE', 'CALLS', 'OK', 'EMPTY', 'FAILED', 'TIMEOUT', 'N/A', 'LAST', 'WHEN', 'LATENCY']);
  assert.deepEqual(shown.rows, [
    ['Title of steady', '4', '4', '·', '·', '·', '·', 'ok', '2m ago', '0.4 s'],
    ['Title of moody', '5', '·', '4', '1', '·', '·', 'empty', '2m ago', '0.0 s'],
    ['Title of slow', '5', '4', '·', '·', '1', '·', 'timeout', '2m ago', '5.0 s'],
    ['Title of plain', '3', '3', '·', '·', '·', '1', 'n/a', '2m ago', '·'],
    ['Title of hidden', '·', '·', '·', '·', '·', '·', 'unavailable', '2m ago', '·'],
    ['Title of absent', '·', '·', '·', '·', '·', '·', 'not installed', '2m ago', '·'],
  ]);
  // The same cells, from what the statistics hold: nothing is counted a second time by the pane.
  const dotted = value => value === 0 ? '·' : String(value);
  recorded.forEach((kept, index) => {
    const { calls } = kept;
    assert.deepEqual(shown.rows[index].slice(1, 7), [calls.answered + calls.empty + calls.failed + calls['timed-out'], calls.answered, calls.empty, calls.failed, calls['timed-out'],
      calls['not-applicable']].map(dotted), kept.id);
    assert.equal(shown.rows[index][9], kept.last.durationMs === null ? '·' : `${(kept.last.durationMs / 1000).toFixed(1)} s`, kept.id);
  });
  assert.deepEqual(h.statistics.snapshot(), recorded, 'drawing changes nothing of them');
  // A later call is in the pane at its next drawing, without the pane being opened again.
  await h.call({ query: QUERY, sources: ['moody'] });
  assert.deepEqual(table(pane).rows[1], ['Title of moody', '6', '·', '5', '1', '·', '·', 'empty', 'just now', '0.0 s']);
  pane.handleInput(ESCAPE); await ended(showing, 'the command ends');
});

test('before a call the Stats tab says so, and with no source installed that', () => {
  const none = harness([scriptedSource('one'), scriptedSource('two')], {});
  const fresh = harness([scriptedSource('one'), scriptedSource('two')], { one_tool: direct(emptyAnswer) });
  for (const [h, note] of [[none, '  No source is installed: recall has nothing to search.'], [fresh, '  No call of recall has run in this session yet.']]) {
    const { pane } = h.open();
    pane.handleInput(TAB);
    assert.deepEqual(table(pane).rows, [['Title of one', '·', '·', '·', '·', '·', '·', 'never', '·', '·'], ['Title of two', '·', '·', '·', '·', '·', '·', 'never', '·', '·']]);
    assert.ok(lines(pane).includes(note), lines(pane).join('\n'));
    pane.handleInput(ESCAPE);
  }
});

test('nothing of a query, a hit or a reason is in what the pane holds, draws or says as text', async () => {
  const h = await sessionOfCalls();
  const { pane, showing } = h.open();
  const drawn = [];
  for (const key of [null, TAB, LEGEND, ESCAPE, TAB]) {
    if (key !== null) pane.handleInput(key);
    for (const width of [40, 60, 100, 160]) drawn.push(...pane.render(width));
  }
  await h.command({ ...h.ctx, mode: 'rpc', hasUI: false });
  const [entry] = collectPonyEntries(h.bus);
  // What the pane holds is its options and what it reads at a drawing: the model of this session.
  const model = recallPaneModel(h.sources, toolsNow(h.pi), h.statistics.snapshot(), h.timers.now());
  const everything = [...drawn, h.notices.at(-1).message, JSON.stringify(entry.summary(h.ctx)), inspect(pane, { depth: 8, showHidden: true }), inspect(model, { depth: 8 })].join('\n');
  for (const marker of [QUERY, SECRET_REASON, 'excerpt', 'hit 1', 'steady hit', 'gateway']) assert.equal(everything.includes(marker), false, marker);
  assert.ok(everything.includes('Title of steady') && everything.includes('timeout'), 'the text that was searched is the pane\'s');
  pane.handleInput(ESCAPE); await ended(showing, 'the command ends');
  // The same where the failure is the last thing a source did, so that what is kept of a last call is searched too.
  const broken = harness([scriptedSource('broken')], { broken_tool: direct(async () => ({ error: `${SECRET_REASON} about ${QUERY}` })) });
  assert.ok((await broken.call({ query: QUERY })).content[0].text.includes(SECRET_REASON), 'the answer of the call has the reason');
  const after = broken.open();
  after.pane.handleInput(TAB);
  await broken.command({ ...broken.ctx, mode: 'rpc', hasUI: false });
  const kept = [...after.pane.render(100), broken.notices.at(-1).message, JSON.stringify(collectPonyEntries(broken.bus)[0].summary(broken.ctx)), inspect(after.pane, { depth: 8, showHidden: true }),
    inspect(recallPaneModel(broken.sources, toolsNow(broken.pi), broken.statistics.snapshot(), broken.timers.now()), { depth: 8 })].join('\n');
  for (const marker of [QUERY, SECRET_REASON]) assert.equal(kept.includes(marker), false, marker);
  assert.ok(kept.includes('failed'), 'the last call is the failed one');
  after.pane.handleInput(ESCAPE); await ended(after.showing, 'the command ends');
});

test('at 60 columns the Sources tab is a record a source and the Stats tab drops whole columns and names them', async () => {
  // A name as long as an MCP tool's makes the table of the Sources tab wider than 60 columns. It is not an MCP tool's,
  // so that the words for one, which are the call's and are tried where the states are, do not decide the wrapping here.
  const long = 'long_chronicle__search_sessions';
  const remote = scriptedSource('docs', { tools: [long], plan: query => ({ kind: 'call', call: { tool: long, args: { ...query } }, searched: 'the docs' }) });
  const narrow = harness([remote, scriptedSource('one')], { one_tool: direct(emptyAnswer) });
  const sources = narrow.open().pane;
  assert.deepEqual(lines(sources, 60), ['── Recall   Sources   Stats  ───────────────────────────────', '  1 of 1 installed source available',
    `  Title of docs · ${long} ·`, '    not\u00a0installed', '  Title of one · one_tool · available',
    `  Title of docs: its tool ${long}`, '    is not registered in this session',
    '────────────────────────────────────────────────────────────', 'tab next tab  ↑↓ scroll  PgUp/PgDn page  ? legend  esc close']);
  // A little wider, the table stands without the column it can give up, and names it; at 100 it is whole.
  assert.deepEqual(lines(sources, 70).slice(1, 4), ['  SOURCE         TOOL                             NOW', `  Title of docs  ${long}  not installed`, '  Title of one   one_tool                         available']);
  assert.ok(lines(sources, 70).includes('  hidden at this width: EXPOSURE'));
  assert.deepEqual(lines(sources, 100).slice(0, 3), ['── Recall   Sources   Stats  ────────────────────────────────── 1 of 1 installed source available ──',
    '  SOURCE         TOOL                             EXPOSURE  NOW', `  Title of docs  ${long}  ·         not installed`]);
  assert.equal(lines(sources, 100).some(line => line.includes('hidden at this width')), false);

  const h = await sessionOfCalls();
  const { pane, showing } = h.open();
  pane.handleInput(TAB);
  const stats = lines(pane, 60);
  assert.deepEqual(stats.slice(0, 4), ['── Recall   Sources   Stats  ───────────────────────────────', '  4 of 5 installed sources available',
    '  SOURCE           CALLS  OK  FAILED  TIMEOUT  LAST', '  Title of steady      4   4       ·        ·  ok']);
  assert.ok(stats.includes('  hidden at this width: LATENCY, WHEN, N/A, EMPTY'));
  // Narrower still, the next column goes; below the narrowest table a source is a record of what is not zero.
  assert.equal(lines(pane, 52)[2], '  SOURCE           CALLS  OK  FAILED  LAST');
  assert.ok(lines(pane, 52).join(' ').replace(/\s+/g, ' ').includes('hidden at this width: LATENCY, WHEN, N/A, EMPTY, TIMEOUT'));
  assert.deepEqual(lines(pane, 40).slice(2, 6), ['  Title of steady · ok\u00a04 · last\u00a0ok', '  Title of moody · failed\u00a01 · last\u00a0empty', '  Title of slow · ok\u00a04 · last\u00a0timeout', '  Title of plain · ok\u00a03 · last\u00a0n/a']);
  for (const width of [40, 60]) for (const tab of [TAB, TAB]) { pane.handleInput(tab); assert.ok(pane.render(width).every(line => line.length <= width), `${width}`); }
  // At 100 the table is whole and names nothing.
  assert.equal(lines(pane, 100).some(line => line.includes('hidden at this width')), false);
  assert.equal(lines(pane, 100)[1], '  SOURCE           CALLS  OK  EMPTY  FAILED  TIMEOUT  N/A  LAST           WHEN      LATENCY');
  pane.handleInput(ESCAPE); await ended(showing, 'the command ends');
});

test('the legend says when each source is offered and the bounds of a call, and has no test', () => {
  const h = harness([scriptedSource('one'), scriptedSource('two')], {});
  const { pane } = h.open();
  pane.handleInput(LEGEND);
  const text = lines(pane, 400).join('\n');
  assert.ok(lines(pane)[0].startsWith('── Recall · Sources · legend ──'));
  for (const sentence of ['Title of one: one offers it while it is switched on.', 'Title of two: two offers it while it is switched on.',
    'A local source has 5 s, a remote one 15 s, a call 20 s in all.', 'This pane shows and does not search: a pane cannot run a tool.']) assert.ok(text.includes(sentence), sentence);
  assert.equal(lines(pane).at(-1), '↑↓ scroll  PgUp/PgDn page  esc back');
  // Esc goes back to the tab; a second one closes.
  pane.handleInput(ESCAPE);
  assert.equal(h.panes[0].closed, false);
  assert.equal(lines(pane).at(-1), 'tab next tab  ↑↓ scroll  PgUp/PgDn page  ? legend  esc close');
  pane.handleInput(ESCAPE);
  assert.equal(h.panes[0].closed, true);
});

test('read-only: no key and no click changes the session, the tools or the statistics', async () => {
  const h = await sessionOfCalls();
  const before = { statistics: h.statistics.snapshot(), tools: structuredClone(Object.fromEntries(Object.entries(h.tools).map(([name, tool]) => [name, [tool.exposure, tool.active]]))),
    registered: h.registered.length, commands: [...h.commands.keys()], timers: h.timers.waiting() };
  const { pane, showing, record } = h.open();
  h.used.length = 0;
  const click = (x, y) => ({ type: 'click', button: 'left', x, y, screenX: x, screenY: y, width: 100, height: 20 });
  const keys = [TAB, SHIFT_TAB, LEGEND, '\x1b[A', '\x1b[B', '\x1b[5~', '\x1b[6~', '\x1b[H', '\x1b[F', '\r', ' ', '\x13', '\x03', '\x7f', 'e', 'r', 'l', 'd', 's', 't', '0', '9', '/', '!',
    ...'abcdefghijklmnoprstuvwxyz'];
  for (const key of keys) {
    pane.handleInput(key);
    pane.render(100);
    if (key === LEGEND) pane.handleInput(LEGEND);
  }
  pane.render(100);
  for (const x of [0, 5, 14, 22, 26, 40, 99]) { pane.handleMouse(click(x, 0)); pane.render(100); }
  pane.handleMouse({ type: 'wheel', wheelDelta: 3, x: 1, y: 3, screenX: 1, screenY: 3, width: 100, height: 20 });
  assert.equal(record.closed, false, 'none of these closes the pane either');
  assert.deepEqual(new Set(h.used), new Set(['getAllTools', 'getActiveTools']), 'the pane reads the tools and asks nothing else of pi');
  assert.deepEqual({ statistics: h.statistics.snapshot(), tools: Object.fromEntries(Object.entries(h.tools).map(([name, tool]) => [name, [tool.exposure, tool.active]])),
    registered: h.registered.length, commands: [...h.commands.keys()], timers: h.timers.waiting() }, before);
  assert.deepEqual(h.notices, []);
  // A click on a tab shows that tab, and `q` closes as Esc does.
  pane.handleMouse(click(22, 0));
  assert.equal(table(pane).columns[1], 'CALLS');
  pane.handleMouse(click(14, 0));
  assert.equal(table(pane).columns[1], 'TOOL');
  pane.handleInput('q'); await ended(showing, 'the command ends');
  assert.equal(record.closed, true);
});

test('a fault while the pane opens or draws stays in the notification or in the pane, and the tool goes on', async () => {
  const sources = [scriptedSource('one')];
  const h = harness(sources, { one_tool: direct(async () => hitsOf('one', 1)) });
  // The tools cannot be read when the command is given: one notification, no pane, nothing left subscribed.
  h.failure.getAllTools = new Error('the registry is broken');
  await ended(h.command(), 'the command ends');
  assert.deepEqual([h.notices, h.panes.length, h.subscriptions()], [[{ message: 'Recall: the registry is broken', level: 'error' }], 0, []]);
  await ended(h.command({ ...h.ctx, mode: 'print', hasUI: false }), 'the command ends');
  assert.deepEqual(h.notices.at(-1), { message: 'Recall: the registry is broken', level: 'error' });
  // They cannot be read while the pane is open: the pane says so, takes its keys and closes.
  h.failure.getAllTools = null;
  const { pane, showing, record } = h.open();
  h.failure.getAllTools = new Error('the registry broke later');
  for (const width of [60, 100]) assert.ok(lines(pane, width).join(' ').replace(/\s+/g, ' ').includes('The pane could not read its state: the registry broke later'));
  for (const key of [TAB, LEGEND, ESCAPE, TAB]) { pane.handleInput(key); pane.render(100); }
  assert.equal(record.closed, false);
  // The overview's row fails alone: the summary throws to the overview, which marks the row.
  assert.throws(() => collectPonyEntries(h.bus)[0].summary(h.ctx), /the registry broke later/);
  h.failure.getAllTools = null;
  assert.deepEqual(table(pane).rows, [['Title of one', 'one_tool', 'direct', 'available']], 'mended, the pane is what it is without a fault');
  // The command given again closes the pane whatever a reading would do, and says nothing.
  h.failure.getAllTools = new Error('the registry broke again');
  await ended(h.command(), 'the command given again ends');
  assert.deepEqual([record.closed, h.notices.length, h.subscriptions()], [true, 2, []]);
  await ended(showing, 'the command ends');
  h.failure.getAllTools = null;
  // Statistics that hold no row of a source are a broken invariant, said and not drawn as zeros.
  assert.throws(() => recallPaneModel(sources, { registered: [], active: new Set() }, [], 0), /no statistics are kept for the source one/);
  const answer = await h.call({ query: QUERY });
  assert.deepEqual(answer.details.groups.map(group => [group.id, group.hits.length]), [['one', 1]]);
  assert.deepEqual(h.notices.filter(notice => notice.level === 'error').length, 2);
});

test('what the pane holds is released when it closes, when its session ends and when another starts; the command toggles', async () => {
  const h = harness([scriptedSource('one')], { one_tool: direct(emptyAnswer) });
  await settled();
  const held = () => process.getActiveResourcesInfo().sort();
  const atStart = held();
  assert.deepEqual(h.subscriptions(), []);
  // Closed by its own key.
  let opened = h.open();
  assert.deepEqual(h.subscriptions(), [['session_shutdown', 1], ['session_start', 1]], 'while a pane is open, and only then, the end of its session is listened for');
  opened.pane.handleInput(ESCAPE); await ended(opened.showing, 'the command ends');
  assert.deepEqual([opened.record.closed, h.subscriptions()], [true, []]);
  // Closed by the end of the session, and by the start of another.
  for (const event of ['session_shutdown', 'session_start']) {
    opened = h.open();
    h.emit(event);
    await ended(opened.showing, `${event}: the command ends`);
    assert.deepEqual([opened.record.closed, h.subscriptions()], [true, []], event);
    const before = h.statistics.snapshot();
    for (const key of [TAB, LEGEND, ESCAPE, 'q']) opened.pane.handleInput(key);
    assert.deepEqual(h.statistics.snapshot(), before);
  }
  // The command given again while a pane is open closes that pane and opens none.
  opened = h.open();
  const panes = h.panes.length;
  await ended(h.command(), 'the second command ends');
  await ended(opened.showing, 'the first command ends');
  assert.deepEqual([opened.record.closed, h.panes.length, h.subscriptions()], [true, panes, []]);
  // And after all of it the command opens a pane as at first.
  opened = h.open();
  assert.deepEqual(table(opened.pane).rows, [['Title of one', 'one_tool', 'direct', 'available']]);
  opened.pane.handleInput(ESCAPE); await ended(opened.showing, 'the command ends');
  await settled();
  assert.deepEqual([h.subscriptions(), h.timers.waiting(), held()], [[], 0, atStart], 'no handler, timer or handle is left');
  assert.deepEqual(h.notices, []);
});

test('outside the terminal interface the command says the same facts as one notification and opens nothing', async () => {
  const h = await sessionOfCalls();
  h.timers.time += 125_000;
  for (const context of [{ ...h.ctx, mode: 'rpc', hasUI: true }, { ...h.ctx, mode: 'print', hasUI: false }, { ...h.ctx, mode: 'tui', hasUI: false }]) {
    h.notices.length = 0;
    await ended(h.command(context), 'the command ends');
    assert.deepEqual([h.notices.length, h.notices[0].level, h.panes.length, h.subscriptions()], [1, 'info', 0, []]);
    assert.equal(h.notices[0].message, [
      'Recall: 4 of 5 installed sources available', '', 'Sources:',
      '- Title of steady (steady): available; tool steady_tool (direct)', '- Title of moody (moody): available; tool moody_tool (direct)', '- Title of slow (slow): available; tool slow_tool (direct)',
      '- Title of plain (plain): available; tool plain_tool (direct)',
      '- Title of hidden (hidden): hidden; tool hidden_tool (hidden); its tool hidden_tool is withdrawn: hidden offers it while it is switched on',
      '- Title of absent (absent): not installed; tool absent_tool (not registered); its tool absent_tool is not registered in this session',
      '', 'Calls of recall in this session, a source:',
      '- Title of steady (steady): 4 calls (4 ok, 0 empty, 0 failed, 0 timeout), 0 not applicable; last: ok, 2m ago, 0.4 s',
      '- Title of moody (moody): 5 calls (0 ok, 4 empty, 1 failed, 0 timeout), 0 not applicable; last: empty, 2m ago, 0.0 s',
      '- Title of slow (slow): 5 calls (4 ok, 0 empty, 0 failed, 1 timeout), 0 not applicable; last: timeout, 2m ago, 5.0 s',
      '- Title of plain (plain): 3 calls (3 ok, 0 empty, 0 failed, 0 timeout), 1 not applicable; last: n/a, 2m ago',
      '- Title of hidden (hidden): 0 calls (0 ok, 0 empty, 0 failed, 0 timeout), 0 not applicable; last: unavailable, 2m ago',
      '- Title of absent (absent): 0 calls (0 ok, 0 empty, 0 failed, 0 timeout), 0 not applicable; last: not installed, 2m ago',
    ].join('\n'));
  }
  assert.equal(recallText(recallPaneModel([], { registered: [], active: new Set() }, [], 0)), 'Recall: no source installed\n\nSources:\n\nCalls of recall in this session, a source:');
});

test('the overview gets one entry, whose action is the command and whose summary is the pane\'s facts in short', async () => {
  const h = await sessionOfCalls();
  const entries = collectPonyEntries(h.bus);
  assert.deepEqual(entries.map(entry => [entry.id, entry.title, entry.actions]), [['recall', 'Recall', [{ key: 'enter', label: 'recall', command: 'recall' }]]]);
  assert.ok(entries[0].order > 300 && entries[0].order < 400, 'with the reference panes');
  assert.deepEqual(entries[0].summary(h.ctx), { state: { text: '4 of 5 installed sources available', state: 'settled' }, facts: [[
    { label: 'Sources', value: [{ text: 'Title of steady' }, { text: 'Title of moody' }, { text: 'Title of slow' }, { text: 'Title of plain' }, { text: 'Title of hidden hidden', state: 'attention' },
      { text: 'Title of absent not installed', state: 'settled' }] },
    { label: 'Calls', value: [{ text: '17 of a source in this session' }, { text: '2 failed or timed out', state: 'attention' }] },
  ]] });
  const none = harness([scriptedSource('one')], {});
  assert.deepEqual(collectPonyEntries(none.bus)[0].summary(none.ctx), { state: { text: 'no source installed', state: 'attention' }, facts: [[
    { label: 'Sources', value: [{ text: 'Title of one not installed', state: 'settled' }] }, { label: 'Calls', value: [{ text: 'none in this session yet' }] }]] });
  // A call in which no source was asked is a call: the overview does not say that there was none.
  await none.call({ query: QUERY });
  assert.deepEqual(collectPonyEntries(none.bus)[0].summary(none.ctx).facts[0][1], { label: 'Calls', value: [{ text: 'no source asked in this session yet' }] });
});

test('real Pi: the pane\'s rows for the two local sources are what a real call of the same session answers, and the command leaves no handler', { timeout: 60000 }, async t => {
  // The Historian is off and this project's journal has no episode: its tool is registered and hidden.
  let api = null;
  const f = await realSession(t, { history: archivableHistory, beside: [(pi) => { api = pi; }] });
  await archive(f);
  const rowsNow = () => recallPaneModel(SOURCES, toolsNow(api), SOURCES.map(source => ({ id: source.id, calls: NO_CALLS, hits: 0, last: null })), 0).sources;
  const [withdrawn] = await f.turn([{ id: 'withdrawn', name: 'recall', arguments: { query: 'kestrel gateway', limit: 1 } }]);
  const LOCAL = ['historian', 'archive'];
  const local = list => list.filter(each => LOCAL.includes(each.id));
  assert.deepEqual(local(rowsNow()).map(row => [row.id, row.tools, row.now, row.reason]), [
    ['historian', [{ name: HISTORIAN_TOOL, exposure: 'hidden' }], 'hidden', withdrawn.details.silent.find(source => source.id === 'historian').reason],
    ['archive', [{ name: ARCHIVE_TOOL, exposure: 'direct' }], 'available', null],
  ]);
  assert.deepEqual(withdrawn.details.groups.map(group => group.id), ['archive']);
  // A direct tool left out of the active tools: inactive, in the call's words.
  f.session.setActiveToolsByName(f.session.getActiveToolNames().filter(name => name !== ARCHIVE_TOOL));
  const [inactive] = await f.turn([{ id: 'inactive', name: 'recall', arguments: { query: 'kestrel gateway', limit: 1 } }]);
  assert.deepEqual(local(rowsNow()).map(row => [row.id, row.now, row.reason]), local(inactive.details.silent).map(source => [source.id, source.id === 'historian' ? 'hidden' : 'inactive', source.reason]));
  assert.deepEqual(local(inactive.details.silent).map(source => source.status), ['unavailable', 'unavailable']);
  // The command in a session without a terminal interface: it answers as text, and nothing stays registered for it.
  await f.session.prompt('/recall');
  const extension = f.loader.getExtensions().extensions.find(each => each.path.endsWith('ponygirls-recall'));
  assert.deepEqual([extension.handlers.size, [...extension.commands.keys()]], [0, ['recall']]);
  assert.deepEqual(f.errors, []);
});

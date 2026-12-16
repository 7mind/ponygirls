import assert from 'node:assert/strict';
import { mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import test from 'node:test';
import { visibleWidth } from '@earendil-works/pi-tui';
import * as sdk from '@earendil-works/pi-coding-agent';
import { PLAIN_THEME } from '@ponygirls/pi-ui';
import picker from './ponygirls-model-picker.ts';
import codexLimits, { registerCodexLimits } from './ponygirls-codex-limits/index.ts';

const old = { provider: 'fixture', id: 'gpt-6.2-astra', api: 'openai-responses', contextWindow: 872000, maxTokens: 48000, reasoning: true };
const next = { ...old, id: 'gpt-6.10-astra' };
const key = m => `${m.provider}/${m.id}`;
const high = { id: 'fixture/a', key: key(old), effort: 'high' };
const medium = { id: 'fixture/b', key: key(old), effort: 'medium' };
const up = '\x1b[A', down = '\x1b[B', left = '\x1b[D', right = '\x1b[C', enter = '\r', esc = '\x1b';
const upgrade = '\x15', context = '\x17';

function fixture(t) {
  const dir = mkdtempSync(join(tmpdir(), 'picker-'));
  const previous = process.env.PI_CODING_AGENT_DIR;
  process.env.PI_CODING_AGENT_DIR = dir;
  t.after(() => {
    if (previous === undefined) delete process.env.PI_CODING_AGENT_DIR;
    else process.env.PI_CODING_AGENT_DIR = previous;
    rmSync(dir, { recursive: true });
  });
  return dir;
}

function host(t, models, favourites) {
  const file = join(fixture(t), 'model-picker.json');
  const save = state => writeFileSync(file, JSON.stringify(state));
  save({ favourites, selections: [] });
  const commands = new Map(), events = new Map(), notices = [];
  const terminal = { rows: 20 };
  const ctx = {
    mode: 'tui', scopedModels: [], model: old, thinkingLevel: 'high', idle: true,
    isIdle: () => ctx.idle, getContextUsage: () => ({ tokens: 1000, contextWindow: ctx.model.contextWindow }),
    modelRegistry: { getAvailable: () => models, find: (provider, id) => models.find(m => m.provider === provider && m.id === id) },
    ui: { notify: (message, type) => notices.push({message, type}) },
  };
  const pi = {
    events: { on() {}, emit() {} }, registerShortcut() {}, registerProvider() {},
    registerCommand: (name, spec) => commands.set(name, spec), on: (name, handler) => events.set(name, handler),
    getSettings: () => ({}), getThinkingLevel: () => ctx.thinkingLevel,
    setModel: async m => { ctx.model = m; ctx.thinkingLevel = 'low'; return true; },
    setThinkingLevel: level => { ctx.thinkingLevel = level; },
  };
  picker(pi);
  async function dialog(name, actions) {
    let failure, opened = false;
    ctx.ui.custom = (build, options) => {
      opened = true;
      let value, closed = false;
      const component = build({terminal, requestRender() {}}, PLAIN_THEME, {}, result => { closed = true; value = result; });
      const render = width => {
        const lines = component.render(width);
        assert.ok(lines.every(line => visibleWidth(line) <= width));
        const {margin, maxHeight} = options.overlayOptions;
        const limit = typeof maxHeight === 'number' ? maxHeight : Math.floor(terminal.rows * parseInt(maxHeight) / 100);
        assert.ok(lines.length <= Math.min(limit, terminal.rows - 2 * margin), `Overlay too tall: ${lines.length} in ${terminal.rows} rows`);
        return lines;
      };
      const send = (...keys) => { for (const k of keys) { assert.ok(!closed); component.handleInput(k); } };
      const click = (lines, label) => {
        const y = lines.findIndex(line => line.includes(label));
        assert.ok(y >= 0, `Missing ${label} in ${lines.join('\n')}`);
        component.handleMouse({ type: 'click', button: 'left', x: visibleWidth(lines[y].split(label)[0]), y });
      };
      try {
        render(58);
        actions({send, render, click, closed: () => closed});
        if (!closed) send(esc);
      } catch (error) { failure = error; }
      return value;
    };
    await commands.get(name).handler('', ctx);
    assert.ok(opened);
    if (failure) throw failure;
  }
  return { ctx, pi, notices, terminal, save, read: () => JSON.parse(readFileSync(file, 'utf8')),
    models: actions => dialog('pick-model', actions), effort: actions => dialog('pick-thinking', actions),
    emit: name => events.get(name)({}, ctx) };
}

test('typing the dotted version selects the same model as its full provider/id', async t => {
  const h = host(t, [next, old], [{...high, key:key(next)}, medium]);
  for (const query of ['6.2', key(old)]) {
    await h.models(({send}) => send(...query, enter));
    assert.equal(h.ctx.thinkingLevel, medium.effort);
    assert.equal(h.ctx.model.id, old.id);
  }
});

test('All applies the same most recently stored favourite on click and Enter', async t => {
  const h = host(t, [old], [high, medium]);
  for (const pointer of [true,false]) {
    h.ctx.thinkingLevel = 'high';
    await h.models(({send,render,click}) => {
      send('\t');
      if (pointer) click(render(58), old.id); else send(enter);
    });
    assert.equal(h.ctx.thinkingLevel, medium.effort);
    assert.equal(h.read().selections.at(-1).key,medium.id);
  }
});

test('Ctrl+U upgrades every filter match and undoes the batch without losing pins or selection history', async t => {
  const pinned = {...high, windowTokens:303007};
  const hidden = {id:'fixture/c', key:'fixture/gpt-6.1-sol'};
  const h = host(t, [old,next,{...next,id:'gpt-6.11-sol'}], [medium,pinned,hidden]);
  const before = {favourites:[medium,pinned,hidden],selections:[{key:high.id,at:20}]};
  h.save(before);
  await h.models(({send,render,closed}) => {
    send(...'6.2',upgrade);
    assert.equal(closed(),false);
    assert.deepEqual(h.read(),{...before,favourites:[{...medium,key:key(next)},{...pinned,key:key(next)},hidden]});
    assert.ok(render(58).some(line=>line.includes(next.id)));
    send(down,upgrade);
    assert.deepEqual(h.read(),before);
  });
  assert.equal(h.ctx.model,old);
});

test('Ctrl+U merges identical destinations, preserves distinct pins, and restores merged rows on undo', async t => {
  const earlier = {...old, id:'gpt-6.2.1-astra'};
  const converging = {...high, id:'fixture/converging', key:key(earlier)};
  const existing = {...high, id:'fixture/target', key:key(next)};
  const pinned = {...high, id:'fixture/pinned', windowTokens:303007};
  const before = {favourites:[high,medium,existing,pinned,converging], selections:[{key:existing.id, at:20}]};
  const h = host(t, [old,earlier,next], before.favourites);
  h.save(before);
  await h.models(({send}) => {
    send(...'6.2',upgrade);
    assert.deepEqual(h.read(), {...before, favourites:[{...medium,key:key(next)},existing,{...pinned,key:key(next)}]});
    const added = {id:'fixture/added', key:key(old)};
    const selections = [...before.selections,{key:pinned.id,at:30}];
    h.save({favourites:[...h.read().favourites,added], selections});
    send(upgrade);
    assert.deepEqual(h.read(), {favourites:[...before.favourites,added],selections});
  });
});

test('batch undo refuses to overwrite a merged favourite recreated by another session', async t => {
  const duplicate = {...high, id:'fixture/duplicate'};
  const h = host(t, [old,next], [high,duplicate,medium]);
  await h.models(({send}) => {
    send(upgrade);
    const upgraded = [{...high,key:key(next)}, {...medium,key:key(next)}];
    assert.deepEqual(h.read().favourites,upgraded);
    const concurrent = {favourites:[...upgraded, {...duplicate,windowTokens:200000}], selections:[]};
    h.save(concurrent);
    send(upgrade);
    assert.deepEqual(h.read(),concurrent);
  });
  assert.equal(h.notices.filter(n=>n.type==='error').length,1);
});

test('the footer upgrades off-screen and retired entries across series but skips incompatible pins and stale targets', async t => {
  const sol = {...next,id:'gpt-6.8-sol',reasoning:false};
  const removed = {...next,id:'gpt-6.5-luna'};
  const models = [next, old, sol, removed];
  const variants = Array.from({length:18},(_,i)=>({...medium,id:`fixture/variant-${i}`,windowTokens:200000+i}));
  const retired = {id:'fixture/retired',key:'fixture/gpt-6.1-sol'};
  const unchanged = [
    {id:'fixture/current',key:key(next)}, {...high,windowTokens:next.contextWindow+1},
    {...retired,id:'fixture/pinned',effort:'high'}, {id:'fixture/missing',key:'fixture/gpt-6.1-luna'},
  ];
  const h = host(t, models, [...unchanged,...variants,retired]);
  await h.models(({render,click,send,closed})=>{
    const lines = render(58);
    models.pop();
    click(lines,'^U');
    assert.deepEqual(h.read().favourites,[...unchanged,...variants.map(v=>({...v,key:key(next)})),{...retired,key:key(sol)}]);
    assert.equal(closed(),false);
    render(58);
    send(upgrade);
    assert.deepEqual(h.read().favourites,[...unchanged,...variants,retired]);
  });
  assert.equal(h.ctx.model,old);
});

test('a stale member stops the entire save or undo, but unrelated concurrent changes survive', async t => {
  const h = host(t,[old,next],[high,medium]);
  const concurrent = {favourites:[high,{...medium,windowTokens:190000}],selections:[]};
  await h.models(({send})=>{
    h.save(concurrent);
    send(upgrade);
    assert.deepEqual(h.read(),concurrent);
  });
  const extra = {id:'fixture/added',key:key(old)};
  const fresh = {...concurrent,favourites:[...concurrent.favourites,extra],selections:[{key:medium.id,at:123}]};
  await h.models(({send})=>{
    h.save(fresh);
    send(upgrade);
    const after = {...fresh,favourites:[{...high,key:key(next)},{...medium,windowTokens:190000,key:key(next)},extra]};
    assert.deepEqual(h.read(),after);
    after.favourites[1].effort = 'low';
    h.save(after);
    send(upgrade);
    assert.deepEqual(h.read(),after);
  });
  assert.equal(h.notices.filter(n=>n.type==='error').length,2);
});

test('a row arrow remains single-entry even when another upgrade can be undone', async t => {
  const h = host(t,[old,next],[high,medium]);
  await h.models(({render,click,send})=>{
    click(render(78),'↑');
    const one = [{...high,key:key(next)},medium];
    assert.deepEqual(h.read().favourites,one);
    click(render(78),'↑');
    assert.deepEqual(h.read().favourites,[one[0],{...medium,key:key(next)}]);
    send(upgrade);
    assert.deepEqual(h.read().favourites,one);
  });
});

test('a removed generation can be upgraded by clicking its target without selecting it', async t => {
  const h = host(t, [next], [high]);
  await h.models(({click,render,closed}) => {
    const lines = render(78);
    assert.ok(lines.some(line => line.includes(old.id)));
    click(lines, '6.10');
    assert.equal(closed(),false);
    assert.equal(h.read().favourites[0].key,key(next));
  });
  assert.equal(h.ctx.model,old);
  await h.models(({send}) => send(enter));
  assert.equal(h.ctx.model.id,next.id);
});

test('an incompatible upgrade, out-of-scope target or stale undo cannot overwrite the saved entry', async t => {
  const models = [old,{...next,reasoning:false}];
  const h = host(t, models,[high]);
  await h.models(({send})=>send(upgrade));
  assert.deepEqual(h.read().favourites,[high]);
  models[1]=next;
  h.ctx.scopedModels=[{model:old}];
  await h.models(({send})=>send(upgrade));
  assert.deepEqual(h.read().favourites,[high]);
  h.ctx.scopedModels=[];
  await h.models(({send})=>{
    send(upgrade);
    assert.equal(h.read().favourites[0].key,key(next));
    const changed={...high,key:key(next),windowTokens:200000};
    h.save({favourites:[changed], selections:[]});
    send(upgrade);
    assert.deepEqual(h.read().favourites,[changed]);
  });
});

test('an edit from a stale row cannot remove or change a concurrent upgrade', async t => {
  const h = host(t, [old, next], [high]);
  const upgraded = { ...high, key: key(next) };
  for (const action of [' ', '\x05']) {
    h.save({ favourites: [high], selections: [] });
    await h.models(({send}) => {
      h.save({ favourites: [upgraded], selections: [] });
      send(action);
      assert.deepEqual(h.read().favourites, [upgraded]);
    });
  }
});

test('a smaller replacement or a limit lowered during editing cannot invalidate a saved window', async t => {
  const pinned = { ...high, windowTokens: 200000 };
  const models = [old, { ...next, contextWindow: 180000 }];
  const h = host(t, models, [pinned]);
  await h.models(({send}) => {
    send(upgrade);
    assert.deepEqual(h.read().favourites, [pinned]);
    send(context, ...'512k');
    models[0] = { ...old, contextWindow: 300000 };
    send(enter);
    assert.deepEqual(h.read().favourites, [pinned]);
  });
});

test('window editor saves a precise favourite, does not switch, and effort edits leave it intact', async t => {
  const h=host(t,[old],[high,medium]);
  await h.models(({send,closed})=>{
    send(down,context,...'0.320001M',enter);
    assert.equal(closed(),false);
    assert.deepEqual(h.read().favourites,[high,{...medium,windowTokens:320001}]);
    send('\x05');
    assert.equal(h.read().favourites[1].windowTokens,320001);
  });
  assert.equal(h.ctx.model,old);
  await h.models(({send})=>send(down,enter));
  assert.equal(h.ctx.model.contextWindow,320001);
  assert.equal(h.ctx.model.maxTokens,old.maxTokens);
  // The pinned entry moved to the top when selected. The other row uses Auto.
  await h.models(({send})=>send(down,enter));
  assert.equal(h.ctx.model.contextWindow,old.contextWindow);
});

test('session window previews, cancels and applies without changing the saved favourite or catalogue; Auto resets',async t=>{
  const h=host(t,[old],[high]);
  await h.effort(({send})=>send(left,up,esc));
  assert.equal(h.ctx.model,old);
  await h.effort(({send,render})=>{send(left,up);render(58);send(enter)});
  assert.equal(h.ctx.model.contextWindow,512000);
  assert.equal(h.ctx.thinkingLevel,'medium');
  await h.effort(({send,closed})=>{send(context,...'999k',enter);assert.equal(closed(),false);send(esc,esc)});
  assert.equal(h.ctx.model.contextWindow,512000);
  await h.effort(({send})=>send(context,...'220k',enter));
  assert.equal(h.ctx.model.contextWindow,220000);
  const codex=new Map();
  registerCodexLimits({...h.pi,on:(name,fn)=>codex.set(name,fn)}, {providerId:old.provider,needsRefresh:()=>false,hasLimit:()=>true});
  await codex.get('input')({},h.ctx);
  assert.equal(h.ctx.model.contextWindow,220000);
  await h.effort(({send})=>send(context,...'auto',enter));
  assert.equal(h.ctx.model.contextWindow,872000);
  assert.equal(h.ctx.thinkingLevel,'medium');
  assert.deepEqual(h.read().favourites,[high]);
});

test('a Codex metadata refresh preserves the pin and effort until the new maximum no longer fits', async t => {
  const models = [old];
  const h = host(t, models, [{ ...high, windowTokens: 218000 }]);
  await h.models(({send}) => send(enter));
  const codex = new Map();
  registerCodexLimits({ ...h.pi, on: (name, fn) => codex.set(name, fn) },
    { providerId: old.provider, needsRefresh: () => false, hasLimit: () => true });
  const refresh = async (window, output) => {
    models[0] = { ...old, contextWindow: window, maxTokens: output };
    await codex.get('before_agent_start')({}, h.ctx);
    assert.equal(h.ctx.model.maxTokens, output);
    assert.equal(h.ctx.thinkingLevel, high.effort);
  };
  await refresh(300000, 32000);
  assert.equal(h.ctx.model.contextWindow, 218000);
  await refresh(180000, 32000);
  assert.equal(h.ctx.model.contextWindow, 180000);
  assert.equal(h.notices.at(-1).type, 'warning');
  assert.equal(h.read().favourites[0].windowTokens, 218000);
});

test('CSI-u digits replace the previous window and clicks on presets use the same draft', async t => {
  const h = host(t, [old], [high]);
  await h.effort(({send}) => send(context, ...[...'310k'].map(c => `\x1b[${c.charCodeAt(0)}u`), enter));
  assert.equal(h.ctx.model.contextWindow, 310000);
  await h.effort(({render, click, send}) => {
    click(render(58), '256k');
    send(right, enter);
  });
  assert.equal(h.ctx.model.contextWindow, 512000);
});

test('effort and context stay usable with a gateway identity exceeding the title width', async t => {
  const model = {...old, provider: 'very-long-gateway-for-demo', id: 'namespace/gpt-6.3-astra'};
  const h = host(t, [model], []);
  h.ctx.model = model;
  await h.effort(({render}) => assert.ok(render(58).some(line => line.includes(key(model)))));
});

test('short overlays keep the focused entry and editor controls within their allocation', async t => {
  const model = { ...old, provider: 'fixture-catalogue' };
  const h = host(t, [model, next], [high, medium, { id: 'fixture/c', key: key(model) }]);
  h.ctx.model = model;
  h.terminal.rows = 14;
  for (const open of [h.models, h.effort]) {
    await open(({send, render}) => {
      render(38);
      send(context, ...'321k');
      assert.ok(render(38).some(line => line.includes('321k')));
      send(esc);
      render(58);
    });
  }
});

test('a context-only pin is not removed by toggling the bare variant on All', async t => {
  const pinned = {id: 'fixture/pinned', key: key(old), windowTokens: 212345};
  const h = host(t, [old], [pinned]);
  await h.models(({send}) => {
    send('\t', ' ');
    assert.equal(h.read().favourites.length, 2);
    send(' ');
    assert.deepEqual(h.read().favourites, [pinned]);
  });
});

test('while busy both controls edit the queued destination, not the current model; revalidate before a turn switch',async t=>{
  const target={...next,contextWindow:400000};
  const models=[old,target];
  const h=host(t,models,[{...medium,key:key(next),windowTokens:200000}]);
  h.ctx.idle=false;
  await h.models(({send})=>send(enter));
  await h.effort(({send})=>send(down,context,...'320k',enter));
  assert.equal(h.ctx.model,old);
  await h.emit('turn_end');
  assert.equal(h.ctx.model.id,next.id);
  assert.equal(h.ctx.model.contextWindow,320000);
  assert.equal(h.ctx.thinkingLevel,'high');
  await h.effort(({send})=>send(context,...'350k',enter));
  models[1]={...target,contextWindow:330000};
  await h.emit('turn_end');
  assert.equal(h.ctx.model.contextWindow,320000);
  assert.ok(h.notices.some(n=>n.type==='warning'));
});

test('a pending session adjustment must not move to a different model at turn end', async t => {
  const h = host(t, [old, next], []);
  h.ctx.idle = false;
  await h.effort(({send}) => send(context, ...'320k', enter));
  h.ctx.model = next;
  await h.emit('turn_end');
  assert.equal(h.ctx.model, next);
  assert.ok(h.notices.some(n => n.type === 'warning'));
});

test('Pi uses the chosen window through Codex refresh without changing registry, effort or output limit', async t => {
  const dir = fixture(t);
  const modelsPath = join(dir, 'models.json');
  const provider = 'openai-codex';
  const { id, contextWindow, maxTokens } = old;
  writeFileSync(modelsPath, JSON.stringify({ providers: { [provider]: {
    baseUrl: 'http://127.0.0.1:1/v1', apiKey: 'fixture-only', api: 'openai-responses',
    models: [{ id, contextWindow, maxTokens, reasoning: true }],
  } } }));
  const settingsManager = sdk.SettingsManager.inMemory({defaultThinkingLevel: 'low'});
  const opts = {cwd: dir, agentDir: dir, settingsManager};
  const resourceLoader = new sdk.DefaultResourceLoader({ ...opts, extensionFactories: [codexLimits, picker],
    noExtensions: true, noSkills: true, noThemes: true, noContextFiles: true, noPromptTemplates: true });
  await resourceLoader.reload();
  assert.deepEqual(resourceLoader.getExtensions().errors, []);
  const modelRuntime = await sdk.ModelRuntime.create({ authPath: join(dir, 'auth.json'), modelsPath, refreshOnCreate: false });
  const { session } = await sdk.createAgentSession({ ...opts, resourceLoader, modelRuntime,
    model: modelRuntime.getModel(provider, id), thinkingLevel: 'high', sessionManager: sdk.SessionManager.inMemory(), tools: [] });
  t.after(() => session.dispose());
  const errors = [];
  let input = '255001';
  const uiContext = {
    setWidget() {}, setFooterOptions() {}, notify(_message, type) { if (type === 'error') errors.push(type); },
    custom: build => new Promise(resolve => {
      const dialog = build({terminal: {rows: 30}}, PLAIN_THEME, {}, resolve);
      dialog.render(58);
      for (const k of [context, ...input, enter]) dialog.handleInput(k);
    }),
  };
  await session.bindExtensions({mode: 'tui', uiContext, onError: error => errors.push(error)});
  assert.equal(session.getContextUsage().contextWindow, contextWindow);
  await session.prompt('/pick-thinking');
  await session.prompt('/codex-limits refresh');
  assert.equal(session.getContextUsage().contextWindow, Number(input));
  assert.equal(session.thinkingLevel, 'high');
  assert.equal(session.model.maxTokens, maxTokens);
  assert.equal(modelRuntime.getModel(provider, id).contextWindow, contextWindow);
  input = 'auto';
  await session.prompt('/pick-thinking');
  assert.equal(session.getContextUsage().contextWindow, contextWindow);
  assert.deepEqual(errors, []);
});

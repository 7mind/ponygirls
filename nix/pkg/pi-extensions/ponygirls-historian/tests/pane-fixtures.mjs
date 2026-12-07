// What the tests of the Historian's panes share: a terminal interface that keeps what the extension shows, and one
// instance of the extension bound to a session in a project and an agent directory of its own.
import { mkdirSync, mkdtempSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { SessionManager } from '@earendil-works/pi-coding-agent';
import registerHistorian from '../index.ts';
import { PreferenceStore } from '../src/preferences.ts';

export const theme = { fg: (_color, value) => value, bg: (_color, value) => value, bold: value => value };
export const keys = { matches: (data, action) => data === '\x1b' && action === 'tui.select.cancel' };

export function uiFixture() {
  const h = { panels: [], notices: [], widgets: new Map(), renders: 0 };
  h.ui = {
    setWidget(key, factory) { h.widgets.set(key, factory); },
    notify(message, level) { h.notices.push({ message, level }); },
    custom(factory) {
      return new Promise(resolve => {
        const record = { component: null, closed: false };
        h.panels.push(record);
        record.component = factory({ terminal: { rows: 40 }, requestRender() { h.renders++; } }, theme, keys, value => { record.closed = true; resolve(value); });
      });
    },
  };
  return h;
}

export const extensionFixture = t => extensionIn(t, () => {});

/** As `extensionFixture`, after `prepare` has seen the agent directory and the project that the session starts in. */
export async function extensionIn(t, prepare) {
  const directory = mkdtempSync(join(tmpdir(), 'historian-status-view-'));
  const agentDir = join(directory, 'agent'), cwd = join(directory, 'project');
  mkdirSync(agentDir); mkdirSync(cwd);
  prepare({ agentDir, cwd });
  const previous = process.env.PI_CODING_AGENT_DIR;
  process.env.PI_CODING_AGENT_DIR = agentDir;
  const manager = SessionManager.inMemory();
  const handlers = new Map(), commands = new Map();
  const startUI = uiFixture(), commandUI = uiFixture();
  const ctxA = { cwd, mode: 'tui', hasUI: true, isProjectTrusted: () => true, sessionManager: manager,
    modelRegistry: { find: () => undefined, getAvailable: () => [] }, ui: startUI.ui };
  registerHistorian({
    on(name, handler) { handlers.set(name, handler); },
    registerCommand(name, command) { commands.set(name, command); },
    registerTool() {},
    appendEntry(type, data) { manager.appendCustomEntry(type, data); },
    events: { emit() {}, on: () => () => {} },
  });
  t.after(async () => {
    try { await handlers.get('session_shutdown')({ type: 'session_shutdown', reason: 'quit' }, ctxA); }
    finally {
      if (previous === undefined) delete process.env.PI_CODING_AGENT_DIR; else process.env.PI_CODING_AGENT_DIR = previous;
      rmSync(directory, { recursive: true, force: true });
    }
  });
  await handlers.get('session_start')({ type: 'session_start' }, ctxA);
  // Commands get a fresh context object, not the session_start object.
  return { agentDir, cwd, manager, startUI, commandUI, ctxA, ctxB: { ...ctxA, ui: commandUI.ui }, command: commands.get('historian'),
    preferences: new PreferenceStore(join(agentDir, 'historian.json')) };
}

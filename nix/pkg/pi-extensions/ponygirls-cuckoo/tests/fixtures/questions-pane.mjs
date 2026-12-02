import { Key, matchesKey } from '@earendil-works/pi-tui';
import { SessionManager } from '@earendil-works/pi-coding-agent';
import { PLAIN_THEME } from '@ponygirls/pi-ui';
import { BUILT_IN_QUESTIONS, SessionQuestionStore, StandingQuestions, validateLayer } from '../../src/questions.ts';
import { QuestionsController } from '../../src/questions-controller.ts';
import { QuestionsPanel } from '../../src/questions-view.ts';

export const keys = { matches(data, action) {
  return action === 'tui.select.cancel' ? matchesKey(data, Key.escape) : action === 'tui.select.confirm' ? matchesKey(data, Key.enter) : action === 'tui.select.up' ? matchesKey(data, Key.up) : matchesKey(data, Key.down);
} };
export const GLOBAL_QUESTION = { id: 'q-5c1e09aa', question: 'Which services have a verify target that was not built on the current tree?' };
export const PROJECT_QUESTION = { id: 'q-19d3b5f2', question: 'Is anything of this work deployed that is not on main?' };
export const SESSION_QUESTION = { id: 'q-a02f66c1', question: 'How many of the 55 merge requests are opened, approved and merged?' };

function memoryStore(place, writes) {
  let content = { questions: [], enabled: {} };
  return { place, read: () => content, write(value) { content = validateLayer(value); writes.push(place); } };
}

/** The questions of the confirmed mockup over the production catalog: one of each layer, and the project switching `review-loop` on. */
export function mockupQuestions() {
  return layeredQuestions(BUILT_IN_QUESTIONS, { questions: [GLOBAL_QUESTION], enabled: {} }, { questions: [PROJECT_QUESTION], enabled: { 'review-loop': true } }, { questions: [SESSION_QUESTION], enabled: {} });
}

/** Real `StandingQuestions` over two stores held in memory and the records of an in-memory session. */
export function layeredQuestions(builtIn, globalLayer, projectLayer, sessionLayer) {
  const writes = []; const manager = SessionManager.inMemory(); const trusted = { value: true };
  const global = memoryStore('/home/owner/.pi/agent/cuckoo-questions.json', writes), project = memoryStore('/work/project/.pi/cuckoo-questions.json', writes);
  const records = { appendEntry(type, data) { manager.appendCustomEntry(type, structuredClone(data)); writes.push('session'); } };
  let next = 0;
  const standing = new StandingQuestions(builtIn, global, () => project, ctx => new SessionQuestionStore(records, ctx.sessionManager), () => `${(0xabc00000 + next++).toString(16)}`);
  const ctx = { cwd: '/work/project', isProjectTrusted: () => trusted.value, sessionManager: manager };
  global.write(globalLayer); project.write(projectLayer);
  new SessionQuestionStore(records, manager).write(sessionLayer);
  writes.length = 0;
  return { standing, ctx, trusted, writes, global, project, manager, session: () => new SessionQuestionStore(records, manager).read() };
}

/** A pane over the real controller and store classes; `inputs` and `edits` are what the dialogs return, in order. */
export function pane(questions) {
  const inputs = [], edits = [], asked = [], applied = [], actions = [];
  const host = {
    read: () => questions.standing.read(questions.ctx),
    newId: reserved => questions.standing.newId(questions.ctx, reserved),
    apply: (scope, changes) => { questions.standing.apply(questions.ctx, scope, changes); },
    applied: scope => { applied.push(scope); },
    showPath: path => path.startsWith('/work/project/') ? path.slice('/work/project/'.length) : path.replace('/home/owner', '~'),
    inputQuestion: async scope => { asked.push(['input', scope]); return inputs.shift(); },
    editQuestion: async (scope, current) => { asked.push(['editor', scope, current]); return edits.shift(); },
  };
  const controller = new QuestionsController(host);
  let closed = false;
  const panel = new QuestionsPanel({ controller, theme: PLAIN_THEME, keys, requestRender() {}, cancel() { closed = true; controller.dispose(); }, runAction: action => { actions.push(action); } });
  /** Press keys; an editor that a key opens is run to its end, as the view does with the pane closed. */
  async function press(...sequence) {
    for (const key of sequence) {
      panel.handleInput(key);
      while (actions.length > 0) await actions.shift().run(new AbortController().signal);
      panel.invalidate();
    }
  }
  return { controller, panel, host, inputs, edits, asked, applied, press, closed: () => closed, actions, lines: width => panel.render(width).map(line => line.replace(/\x1b\[[0-9;]*m/g, '').trimEnd()) };
}

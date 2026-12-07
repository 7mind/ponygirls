import { homedir } from 'node:os';
import { join } from 'node:path';
import { getAgentDir, type ExtensionAPI, type ExtensionContext } from '@earendil-works/pi-coding-agent';
import type { ScopedSettingsOrigin } from '@ponygirls/pi-settings';
import { QUESTION_THREAD, ask } from './src/asking.ts';
import { readInProcess, registerSessionIndexPanes } from './src/pane-command.ts';
import { indexedSetting, sessionIndexSwitch } from './src/settings.ts';
import { DEFAULT_SETTING, type Setting } from './src/setting.ts';
import { recallTool } from './src/tool.ts';
import { startWorker, type WorkerHandle } from './src/worker-host.ts';

/** The index's directory in the agent directory. Nothing makes it while the switch is off. */
export const ROOT_NAME = 'session-index';
/** How many times a session starts its worker again after one ended by itself. A worker ends by itself where it
 *  cannot work (its root is refused, its catalogue is of another format) and would end so again. */
export const WORKER_RESTARTS = 3;
const DIAGNOSTIC_CHARACTERS = 300;
/** A line as Node writes it for an exception that ended a process: the exception's name, then what it says. */
const FAILURE_LINE = /^[A-Za-z_$][\w$]*: \S/;

/** The session index in one session. With its switch off, which is the default, it reads the switch at the
 *  session's start and after each turn and does nothing else: its tool is registered hidden, as the Historian's
 *  is, no worker runs and no index is opened. With the switch on it offers the tool `session_recall` and runs a
 *  worker of the index, which indexes while it holds the index's lease. */
export default function (pi: ExtensionAPI): void {
  const agentDirectory = getAgentDir();
  const root = join(agentDirectory, ROOT_NAME);
  const configuration = sessionIndexSwitch(pi, agentDirectory);
  let on = false;
  /** The scope that decided the switch when the settings were last read: what the /pony overview shows. */
  let source: ScopedSettingsOrigin = 'default';
  let setting: Setting = DEFAULT_SETTING;
  let worker: WorkerHandle | null = null;
  /** How many workers of this session ended by themselves, and what the last one said that was not shown yet. */
  let ended = 0;
  let unsaid: string | null = null;
  /** What the last of them said, kept for the status pane after the warning was shown. */
  let lastEnd: string | null = null;
  let live = false;
  const tool = recallTool({ root: () => on ? root : null, agentDirectory, setting: () => setting, ask, thread: QUESTION_THREAD });
  // Hidden until a session has the switch on, as `historian_recall` is while a session has no journal to offer.
  pi.registerTool({ ...tool, exposure: 'hidden' });
  let offered = false;

  const stopWorker = async (): Promise<void> => {
    const stopping = worker;
    worker = null;
    if (stopping !== null) await stopping.stop();
  };

  /** Brings the tool and the worker to what the settings say now. Settings that cannot be read leave both as they are. */
  const reconcile = (ctx: ExtensionContext): void => {
    if (!live) return;
    let wanted: boolean;
    let decided: ScopedSettingsOrigin;
    let indexed: Setting;
    try {
      const snapshot = configuration.read(ctx);
      wanted = snapshot.values.enabled;
      decided = snapshot.sources.enabled;
      indexed = wanted ? indexedSetting(agentDirectory) : setting;
    } catch {
      return;
    }
    on = wanted;
    source = decided;
    if (offered !== wanted) {
      pi.registerTool({ ...tool, exposure: wanted ? 'direct' : 'hidden' });
      offered = wanted;
    }
    if (!wanted) { void stopWorker(); return; }
    if (unsaid !== null && ctx.hasUI) {
      ctx.ui.notify(`The session index's worker ended${ended > WORKER_RESTARTS ? ' and is not started again in this session' : ''}: ${unsaid}`, 'warning');
      unsaid = null;
    }
    if (worker === null && ended <= WORKER_RESTARTS) {
      const started = startWorker({ root, agentDirectory, setting: indexed });
      worker = started;
      // A worker that ended by itself is started again the next time the settings are read, a few times: then the
      // tool goes on answering from the index as it is, or as another session's worker keeps it.
      void started.exited.then((exit) => {
        if (worker !== started) return;
        worker = null;
        ended += 1;
        // Of what it wrote, the line that names the failure, where there is one.
        const said = exit.diagnostics.split('\n').find((line) => FAILURE_LINE.test(line));
        unsaid = said === undefined ? `it ended with ${exit.signal ?? `code ${exit.code}`}` : said.slice(0, DIAGNOSTIC_CHARACTERS);
        lastEnd = unsaid;
      });
    } else if (worker !== null && indexed !== setting) worker.setSetting(indexed);
    setting = indexed;
  };

  pi.on('session_start', (_event, ctx) => { live = true; ended = 0; unsaid = null; lastEnd = null; reconcile(ctx); });
  pi.on('turn_end', (_event, ctx) => reconcile(ctx));
  pi.on('agent_settled', (_event, ctx) => reconcile(ctx));
  pi.on('session_tree', (_event, ctx) => reconcile(ctx));
  pi.on('session_shutdown', async () => {
    live = false;
    on = false;
    // Withdrawn with the session: a next session of this process is offered the tool by its own settings.
    if (offered) { pi.registerTool({ ...tool, exposure: 'hidden' }); offered = false; }
    await stopWorker();
  });

  // The two panes and the /pony entry: they read this session's half here, and a saved change is carried out by `reconcile`.
  registerSessionIndexPanes(pi, {
    configuration, agentDirectory, root, home: homedir(), reconcile, readIndex: readInProcess,
    half: () => ({ offered, setting, worker: worker === null || worker.pid === undefined ? null : worker.pid,
      ended: lastEnd === null ? null : { said: lastEnd, again: ended <= WORKER_RESTARTS } }),
    found: () => ({ on, source }),
    write: (text) => { process.stdout.write(text); },
  });
}

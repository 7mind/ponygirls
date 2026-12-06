import { join } from 'node:path';
import { getAgentDir, type ExtensionAPI, type ExtensionContext } from '@earendil-works/pi-coding-agent';
import { QUESTION_THREAD, ask } from './src/asking.ts';
import { askProject, type ProjectOutcome } from './src/project-asking.ts';
import { indexedSetting, sessionIndexSwitch } from './src/settings.ts';
import { DEFAULT_SETTING, type Setting } from './src/setting.ts';
import { recallTool } from './src/tool.ts';
import { startWorker, type WorkerHandle } from './src/worker-host.ts';

/** The index's directory in the agent directory. Nothing makes it while the switch is off. */
export const ROOT_NAME = 'session-index';

/** The session index in one session. With its switch off, which is the default, it reads the switch at the
 *  session's start and after each turn and does nothing else: its tool is registered hidden, as the Historian's
 *  is, no worker runs and no index is opened. With the switch on it offers the tool `session_recall` and runs a
 *  worker of the index, which indexes while it holds the index's lease. */
export default function (pi: ExtensionAPI): void {
  const agentDirectory = getAgentDir();
  const root = join(agentDirectory, ROOT_NAME);
  const configuration = sessionIndexSwitch(pi, agentDirectory);
  let on = false;
  let setting: Setting = DEFAULT_SETTING;
  let worker: WorkerHandle | null = null;
  /** A worker of this session ended with a failure: none is started again in this session. */
  let workerFailed = false;
  let live = false;
  /** The project of each working directory that was told: a session's does not change. */
  const projects = new Map<string, string | null>();
  const project = async (cwd: string, bound: number, signal: AbortSignal): Promise<ProjectOutcome> => {
    const known = projects.get(cwd);
    if (known !== undefined) return { kind: 'project', project: known };
    const told = await askProject(cwd, bound, signal);
    if (told.kind === 'project') projects.set(cwd, told.project);
    return told;
  };

  const tool = recallTool({ root: () => on ? root : null, setting: () => setting, project, ask, thread: QUESTION_THREAD });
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
    let indexed: Setting;
    try {
      wanted = configuration.read(ctx).values.enabled;
      indexed = wanted ? indexedSetting(agentDirectory) : setting;
    } catch {
      return;
    }
    on = wanted;
    if (offered !== wanted) {
      pi.registerTool({ ...tool, exposure: wanted ? 'direct' : 'hidden' });
      offered = wanted;
    }
    if (!wanted) { void stopWorker(); return; }
    if (worker === null && !workerFailed) {
      const started = startWorker({ root, agentDirectory, setting: indexed });
      worker = started;
      // A worker that ended by itself failed (its root is refused, its catalogue fails): it would fail again, so
      // this session starts no other. The tool goes on answering from the index that another session's worker keeps.
      void started.exited.then((exit) => { if (worker === started) { worker = null; workerFailed = exit.code !== 0; } });
    } else if (worker !== null && indexed !== setting) worker.setSetting(indexed);
    setting = indexed;
  };

  pi.on('session_start', (_event, ctx) => { live = true; workerFailed = false; reconcile(ctx); });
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
}

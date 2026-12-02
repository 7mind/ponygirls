import { join } from 'node:path';
import { Supervisor } from '../../src/supervisor.ts';
import { GitWorkspaceManager } from '../../src/workspace.ts';
import { FileRunStore } from '../../src/store.ts';
import { HostToolExecutor } from '../../src/sandbox.ts';
import { defaultSupervisorPolicy } from '../../src/policy.ts';
import { DISCOVERY_OFF } from '../../../context-rules/rules.ts';
import { CtlWorker } from '../ctl-worker.ts';
import { testGovernor } from '../fake-worker.ts';
const [root, mode] = process.argv.slice(2);
const dir = join(root, 'state');
let blocked = false;
function pause(detail) {
  process.send(detail);
  Atomics.wait(new Int32Array(new SharedArrayBuffer(4)), 0, 0);
}
class CrashStore extends FileRunStore {
  append(kind, body) {
    if (blocked && mode === 'pre-inode' && kind === 'workspace.allocating' && body.intent.claim?.file) pause({ cwd: join(body.intent.pool.path, body.intent.leaf) });
    return super.append(kind, body);
  }
}
class StopAfterAllocation extends GitWorkspaceManager {
  allocateWriter(repoId, checkout, base, dest, staging, beforeAdd) {
    const allocation = super.allocateWriter(repoId, checkout, base, dest, staging, destination => {
      beforeAdd(destination);
      if (blocked && mode === 'pre-add') pause({ cwd: destination.worktreePath });
    });
    if (blocked && mode.startsWith('allocated')) pause({ cwd: allocation.worktreePath });
    return allocation;
  }
}
class Pause extends HostToolExecutor {
  async exec(spec) {
    if (!blocked) return super.exec(spec);
    process.send({ cwd: spec.cwd });
    return new Promise(() => {});
  }
}
const host = new Pause();
const sup = new Supervisor({ rootId: 'state', rootDir: dir, workspace: new StopAfterAllocation(), store: new CrashStore(dir, 'state'), policy: { ...defaultSupervisorPolicy(), worktreeRoot: join(root, 'pool') }, governor: () => ({ ...testGovernor(), cwd: join(root, 'repo') }), discovery: () => ({ grants: { ...DISCOVERY_OFF, worktree: true }, mainFiles: [] }), executors: { host, sandbox: host }, workerFactory: o => new CtlWorker(o.agentId) });
await sup.spawn('governor', { profile: 'writer', taskName: 'published', message: 'Work.' }, 'published');
blocked = true;
process.on('message', () => {});
await sup.spawn('governor', { profile: 'writer', taskName: 'pending', message: 'Work.', ...(mode === 'prepared' ? { workspacePath: join(root, 'prepared') } : {}) }, 'pending');

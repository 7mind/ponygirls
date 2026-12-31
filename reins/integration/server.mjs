import { spawn } from 'node:child_process';
import { once } from 'node:events';
import { mkdtemp, writeFile, rm } from 'node:fs/promises';
import { createServer } from 'node:net';
import { tmpdir } from 'node:os';
import { isAbsolute, join } from 'node:path';
import { setTimeout as sleep } from 'node:timers/promises';
import { accepts, read } from './wire.mjs';

// Own the server: these tests issue credentials and send synthetic prompts.
// Never accept a URL, a database, credentials or a config file from the environment.
export async function loopbackPort() {
  const listener = createServer();
  listener.listen(0, '127.0.0.1');
  await once(listener, 'listening');
  const port = listener.address().port;
  await new Promise(resolve => listener.close(resolve));
  return port;
}

export async function withProcess(program, args, root, run) {
  const server = spawn(program, args, {
    env: { PATH: program === 'java' ? process.env.PATH : '/no-java', HOME: root }, stdio: ['ignore', 'ignore', 'inherit'],
  });
  await once(server, 'spawn');
  const exit = once(server, 'exit');
  const checkRunning = () => {
    if (server.exitCode !== null || server.signalCode !== null) throw new Error(`Test service stopped: ${server.exitCode ?? server.signalCode}`);
  };
  try {
    const result = await run(checkRunning);
    checkRunning();
    return result;
  } finally {
    if (server.exitCode === null && server.signalCode === null) server.kill('SIGTERM');
    const timer = setTimeout(() => server.kill('SIGKILL'), 10000);
    try {
      const [code, signal] = await exit;
      if (signal === 'SIGKILL' || (signal !== 'SIGTERM' && code !== 0 && code !== 143)) throw new Error(`Service exit ${code}/${signal}`);
    } finally { clearTimeout(timer); }
  }
}

export async function withServer(root, config, demo, run) {
  const directory = process.env.REINS_NATIVE_BIN;
  if (directory !== undefined && !isAbsolute(directory)) throw new Error('REINS_NATIVE_BIN must be absolute');
  const program = directory === undefined ? 'java' : join(directory, 'reins-server');
  const args = directory === undefined ? ['-cp', 'target/server/lib/*', 'reins.Launcher'] : [];
  if (demo) args.push('-u', 'repo:dummy');
  args.push('-c', config, ':reins-server');
  return withProcess(program, args, root, run);
}

export async function withDemo(run) {
  const port = await loopbackPort();
  const base = `http://127.0.0.1:${port}`;
  const root = await mkdtemp(join(tmpdir(), 'reins-live-'));
  const config = join(root, 'test.conf');
  try {
    await writeFile(config, `listen.port = ${port}\nauth.allowedOrigin = "${base}"\n`);
    return await withServer(root, config, true, async checkRunning => {
      const deadline = Date.now() + 30000;
      while (Date.now() < deadline) {
        checkRunning();
        let result;
        try {
          result = await fetch(`${base}/api/versions`, { headers: accepts, redirect: 'error', signal: AbortSignal.timeout(1500) });
        } catch (error) {
          if (error.cause?.code !== 'ECONNREFUSED') throw error;
          await sleep(100);
          continue;
        }
        if (!result.ok) throw new Error(`Unexpected version endpoint: ${result.status}`);
        return await run({ base, versions: await read(result, 'GET'), root });
      }
      throw new Error('Reins demo did not start');
    });
  } finally { await rm(root, { recursive: true, force: true }); }
}

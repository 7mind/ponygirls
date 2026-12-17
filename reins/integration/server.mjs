import { spawn } from 'node:child_process';
import { once } from 'node:events';
import { mkdtemp, writeFile, rm } from 'node:fs/promises';
import { createServer } from 'node:net';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { setTimeout as sleep } from 'node:timers/promises';

// Own the server: these tests issue credentials and send synthetic prompts.
// Never accept a URL, a database, credentials or a config file from the environment.
export async function withDemo(run) {
  const listener = createServer();
  listener.listen(0, '127.0.0.1');
  await once(listener, 'listening');
  const port = listener.address().port;
  await new Promise(resolve => listener.close(resolve));
  const base = `http://127.0.0.1:${port}`;
  const root = await mkdtemp(join(tmpdir(), 'reins-live-'));
  const config = join(root, 'test.conf');
  await writeFile(config, `listen.port = ${port}\nauth.allowedOrigin = "${base}"\n`);
  const server = spawn('java', ['-cp', 'target/server/lib/*', 'reins.Launcher', '-u', 'repo:dummy', '-c', config, ':reins-server'], {
    env: { PATH: process.env.PATH, HOME: root }, stdio: ['ignore', 'ignore', 'inherit'],
  });
  const exit = once(server, 'exit');
  try {
    const deadline = Date.now() + 30000;
    while (true) {
      if (server.exitCode !== null || server.signalCode !== null || Date.now() >= deadline) throw new Error('Reins demo did not start');
      let result;
      try {
        result = await fetch(`${base}/api/versions`, { redirect: 'error', signal: AbortSignal.timeout(1500) });
      } catch (error) {
        if (error.cause?.code !== 'ECONNREFUSED') throw error;
        await sleep(100);
        continue;
      }
      if (!result.ok) throw new Error(`Unexpected version endpoint: ${result.status}`);
      return await run({ base, versions: await result.json(), root });
    }
  } finally {
    if (server.exitCode === null && server.signalCode === null) server.kill('SIGTERM');
    const timer = setTimeout(() => server.kill('SIGKILL'), 10000);
    try { await exit; } finally { clearTimeout(timer); await rm(root, { recursive: true, force: true }); }
  }
}

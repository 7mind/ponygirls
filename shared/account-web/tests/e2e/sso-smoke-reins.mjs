// How the smoke run (sso-smoke.mjs) starts Reins: its demo (`repo:dummy`, in memory, one http origin on loopback),
// which takes the sign-in block (reins/accounts.md). HOCON reads the block as the JSON it is.
import { writeFile } from 'node:fs/promises';
import path from 'node:path';

export const ready = '/api/versions';

export async function launch({ directory, port, origin, block }) {
  const config = path.join(directory, 'reins.conf');
  await writeFile(config, [
    `listen.port = ${port}`,
    `auth.allowedOrigin = ${JSON.stringify(origin)}`,
    'auth.accounts.enabled = true',
    `auth.accounts.sso = ${JSON.stringify(block)}`,
    '',
  ].join('\n'));
  return { args: ['-u', 'repo:dummy', '-c', config, ':reins-server'], env: { PATH: '/no-java', HOME: directory } };
}

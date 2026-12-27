// How the smoke run (sso-smoke.mjs) starts Manure: on the database that the owned PostgreSQL fixture provisioned for
// it (the store of the package's own native checks), content by path on the one loopback origin, accounts on with one
// declared administrator, no dashboard. The block's own members are snake_case in Manure; the smoke's block has none
// that differ (`providers`, `rules`, `otherwise`).
import { mkdir, writeFile } from 'node:fs/promises';
import path from 'node:path';
import { declaredAccounts, ownedDatabase } from './sso-smoke-accounts.mjs';

export const ready = '/api/account/v1/policy';

export async function launch({ directory, port, origin, block }) {
  const { user, keyFile } = await declaredAccounts(directory);
  const dataDirectory = path.join(directory, 'manure-data');
  await mkdir(dataDirectory, { recursive: true });
  const config = path.join(directory, 'manure.json');
  await writeFile(config, JSON.stringify({
    data_dir: dataDirectory, api_origin: origin, content_suffix: '', content_mode: 'path', loopback_dev: true, port,
    dashboard_dir: null, unlock_shell_dir: null, viewer_dir: null, native_mode: 'linked', posix_library: null,
    users: [user], accounts: { enabled: true, key_file: keyFile, issuer: 'Manure (127.0.0.1)', sso: block },
    database: ownedDatabase('manure'),
  }), { mode: 0o600 });
  return { args: ['serve', config], env: { PATH: '/no-path', HOME: directory } };
}

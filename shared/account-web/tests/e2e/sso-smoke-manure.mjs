// How the runs without a browser start Manure (sso-smoke.mjs, sso-rollback.mjs): on the database that the owned
// PostgreSQL fixture provisioned for it (the store of the package's own native checks), content by path on the one
// loopback origin, accounts on, no dashboard. The block's own members are snake_case in Manure; the runs' blocks have
// none that differ (`providers`, `rules`, `otherwise`).
import { randomUUID } from 'node:crypto';
import { mkdir, writeFile } from 'node:fs/promises';
import path from 'node:path';
import { declaredAccounts, jsonEvents, ownedDatabase } from './sso-smoke-accounts.mjs';

export const ready = '/api/account/v1/policy';

const API_VERSION = '1.0.0';

// The smoke run's start: one declared administrator, as whom nobody signs in.
export const launch = async scene => launchDeclared({ ...scene, ...await declaredAccounts(scene.directory) });

// The start with the declared `users` and the accounts' `keyFile` that the caller keeps from one start to the next.
export async function launchDeclared({ directory, port, origin, block, users, keyFile }) {
  const dataDirectory = path.join(directory, 'manure-data');
  await mkdir(dataDirectory, { recursive: true });
  const config = path.join(directory, 'manure.json');
  await writeFile(config, JSON.stringify({
    data_dir: dataDirectory, api_origin: origin, content_suffix: '', content_mode: 'path', loopback_dev: true, port,
    dashboard_dir: null, unlock_shell_dir: null, viewer_dir: null, native_mode: 'linked', posix_library: null,
    users, accounts: { enabled: true, key_file: keyFile, issuer: 'Manure (127.0.0.1)', sso: block },
    database: ownedDatabase('manure'),
  }), { mode: 0o600 });
  return { args: ['serve', config], env: { PATH: '/no-path', HOME: directory } };
}

// A request of Manure's own API as a client that holds the token `secret` makes it: the command `Whoami` is answered
// 200 to a token that authenticates.
export const tokenRequest = secret => ({ method: 'POST', path: '/api/current', headers: { Authorization: `Bearer ${secret}`, 'Content-Type': 'application/json' },
  body: JSON.stringify({ requestId: randomUUID(), apiVersion: API_VERSION, command: { Whoami: {} } }) });

// The fields of the account event that a line of Manure's output is, null for any other line: Manure writes an
// account event as one JSON object of its fields after its mark.
export const accountEvent = jsonEvents('MANURE_ACCOUNT_EVENT ');

// What a start does with an account that was active and holds nothing, once its identity is assigned: Manure deletes
// no account that was active.
export const unusedAccount = 'disabled';

// How the runs without a browser start Chronicle (sso-smoke.mjs, sso-rollback.mjs): `serve-standby` (the API and the
// account plane, no indexing worker, so the model endpoints are never asked) on the database that the owned PostgreSQL
// fixture provisioned for it, as chronicle/scripts/account-e2e.mjs starts the native executable; accounts on.
// Chronicle's memory storage has no accounts of the kind a provider sign-in makes.
import { writeFile } from 'node:fs/promises';
import path from 'node:path';
import { declaredAccounts, ownedDatabase } from './sso-smoke-accounts.mjs';

export const ready = '/api/versions';

const UNUSED_MODEL_ENDPOINT = 'http://127.0.0.1:9/unused';
const EVENT_MARK = 'account security ';

// The smoke run's start: one declared administrator, as whom nobody signs in.
export const launch = async scene => launchDeclared({ ...scene, ...await declaredAccounts(scene.directory) });

// The start with the declared `users` and the accounts' `keyFile` that the caller keeps from one start to the next.
// A user of Chronicle's configuration has neither a type nor a display name nor tokens.
export async function launchDeclared({ directory, port, origin, block, users, keyFile }) {
  const database = ownedDatabase('chronicle');
  const credentialFile = path.join(directory, 'model-credential');
  await writeFile(credentialFile, 'unused\n', { mode: 0o600 });
  const config = path.join(directory, 'chronicle.json');
  await writeFile(config, JSON.stringify({
    listenHost: '127.0.0.1', listenPort: port, allowedOrigin: origin, secureCookies: false,
    jdbcUrl: database.jdbcUrl, databaseUser: database.user, databasePasswordFile: database.passwordFile, databaseLimits: database.limits,
    users: users.map(({ id, login, passwordHashFile, enabled, admin, identities }) => ({ id, login, passwordHashFile, enabled, admin, ...(identities === undefined ? {} : { identities }) })),
    accounts: { enabled: true, keyFile, signup: { enabled: false }, enrollment: { enabled: false }, issuer: 'Chronicle (127.0.0.1)', sso: block },
    maxBodyBytes: 8388608, maxFiles: 16, maxFileBytes: 4194304, maxMessages: 10000, sessionTtlSeconds: 2592000,
    annotation: { requestPolicy: { identity: 'strict-json-schema:responseTokens2048', responseTokens: 2048, body: {} }, endpoint: UNUSED_MODEL_ENDPOINT,
      model: 'unused', revision: 'unused', credentialFile, timeoutSeconds: 60, maxResponseBytes: 65536 },
    embedding: { endpoint: UNUSED_MODEL_ENDPOINT, model: 'unused', revision: 'unused', credentialFile, timeoutSeconds: 60, maxResponseBytes: 1048576,
      dimensions: 1024, queryPrefix: 'query: ', documentPrefix: 'passage: ' },
  }), { mode: 0o600 });
  return { args: ['serve-standby', config], env: { PATH: '/no-path', HOME: directory } };
}

// A request of Chronicle's own API as a client that holds the token `secret` makes it: the upload limits are answered
// 200 to a token that authenticates and has the scope of ingestion.
export const tokenRequest = secret => ({ method: 'GET', path: '/api/ingest/uploads', headers: { Authorization: `Bearer ${secret}` }, body: null });

// The fields of the account event that a line of Chronicle's output is, null for any other line: Chronicle logs an
// account event as its fields, `name=value` with a space between two, after its mark.
export function accountEvent(line) {
  const at = line.indexOf(EVENT_MARK);
  if (at < 0) return null;
  return Object.fromEntries(line.slice(at + EVENT_MARK.length).split(' ').map(field => {
    const cut = field.indexOf('=');
    return [field.slice(0, cut), field.slice(cut + 1)];
  }));
}

// What a start does with an account that was active and holds nothing, once its identity is assigned: Chronicle
// deletes no account that was active.
export const unusedAccount = 'disabled';

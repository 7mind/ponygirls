// How the smoke run (sso-smoke.mjs) starts Chronicle: `serve-standby` (the API and the account plane, no indexing
// worker, so the model endpoints are never asked) on the database that the owned PostgreSQL fixture provisioned for
// it, as chronicle/scripts/account-e2e.mjs starts the native executable; accounts on with one declared administrator.
// Chronicle's memory storage has no accounts of the kind a provider sign-in makes.
import { writeFile } from 'node:fs/promises';
import path from 'node:path';
import { declaredAccounts, ownedDatabase } from './sso-smoke-accounts.mjs';

export const ready = '/api/versions';

const UNUSED_MODEL_ENDPOINT = 'http://127.0.0.1:9/unused';

export async function launch({ directory, port, origin, block }) {
  const { user, keyFile } = await declaredAccounts(directory);
  const database = ownedDatabase('chronicle');
  const credentialFile = path.join(directory, 'model-credential');
  await writeFile(credentialFile, 'unused\n', { mode: 0o600 });
  const config = path.join(directory, 'chronicle.json');
  await writeFile(config, JSON.stringify({
    listenHost: '127.0.0.1', listenPort: port, allowedOrigin: origin, secureCookies: false,
    jdbcUrl: database.jdbcUrl, databaseUser: database.user, databasePasswordFile: database.passwordFile, databaseLimits: database.limits,
    users: [{ id: user.id, login: user.login, passwordHashFile: user.passwordHashFile, enabled: true, admin: true }],
    accounts: { enabled: true, keyFile, signup: { enabled: false }, enrollment: { enabled: false }, issuer: 'Chronicle (127.0.0.1)', sso: block },
    maxBodyBytes: 8388608, maxFiles: 16, maxFileBytes: 4194304, maxMessages: 10000, sessionTtlSeconds: 2592000,
    annotation: { requestPolicy: { identity: 'strict-json-schema:responseTokens2048', responseTokens: 2048, body: {} }, endpoint: UNUSED_MODEL_ENDPOINT,
      model: 'unused', revision: 'unused', credentialFile, timeoutSeconds: 60, maxResponseBytes: 65536 },
    embedding: { endpoint: UNUSED_MODEL_ENDPOINT, model: 'unused', revision: 'unused', credentialFile, timeoutSeconds: 60, maxResponseBytes: 1048576,
      dimensions: 1024, queryPrefix: 'query: ', documentPrefix: 'passage: ' },
  }), { mode: 0o600 });
  return { args: ['serve-standby', config], env: { PATH: '/no-path', HOME: directory } };
}

// How the runs without a browser start Haystack (sso-smoke.mjs, sso-rollback.mjs): on the database that the owned
// PostgreSQL fixture provisioned for it (the store of the package's own native checks), accounts on, no web root.
import { writeFile } from 'node:fs/promises';
import path from 'node:path';
import { declaredAccounts, jsonEvents, ownedDatabase } from './sso-smoke-accounts.mjs';

export const ready = '/api/v1/health';

// The smoke run's start: one declared administrator, as whom nobody signs in.
export const launch = async scene => launchDeclared({ ...scene, ...await declaredAccounts(scene.directory) });

// The start with the declared `users` and the accounts' `keyFile` that the caller keeps from one start to the next.
export async function launchDeclared({ directory, port, origin, block, users, keyFile }) {
  const config = path.join(directory, 'haystack.json');
  await writeFile(config, JSON.stringify({
    listenHost: '127.0.0.1', listenPort: port, webRoot: null, authReloadMs: 1000,
    auth: { activityProjectId: 'agent-activity', users,
      accounts: { enabled: true, keyFile, signup: { enabled: false }, enrollment: { enabled: false }, issuer: 'Haystack (127.0.0.1)', sso: block },
      cookieSecure: true, allowedHosts: ['127.0.0.1'], allowedOrigins: [origin], insecureHttpOrigins: [origin], rateLimit: { windowMs: 60000, max: 600 } },
    database: ownedDatabase('haystack'),
    retrieval: { policy: 'operator-approved-metadata-v1', includeMetadata: true, approvedFieldPrefixes: [], maxChunkBytes: 8192, embedding: null,
      maxConcurrent: 2, maxQueued: 8, batchSize: 4 },
  }), { mode: 0o600 });
  return { args: ['serve', config], env: { PATH: '/no-path', HOME: directory } };
}

// A request of Haystack's own API as a client that holds the token `secret` makes it: `whoami` answers 200 to a
// token that authenticates.
export const tokenRequest = secret => ({ method: 'GET', path: '/api/v1/whoami', headers: { Authorization: `Bearer ${secret}` }, body: null });

// The fields of the account event that a line of Haystack's output is, null for any other line: Haystack writes an
// account event as one JSON object of its fields.
export const accountEvent = jsonEvents('');

// What a start does with an account that was active and holds nothing, once its identity is assigned.
export const unusedAccount = 'deleted';

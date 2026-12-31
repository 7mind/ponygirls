// How the runs without a browser start Blabber (sso-smoke.mjs, sso-rollback.mjs): on the database that the owned
// PostgreSQL fixture provisioned for it (the store of the package's own native check), accounts on, no web root.
import { writeFile } from 'node:fs/promises';
import path from 'node:path';
import { declaredAccounts, jsonEvents, ownedDatabase } from './sso-smoke-accounts.mjs';

export const ready = '/api/v1/health';

// The smoke run's start: one declared administrator, as whom nobody signs in.
export const launch = async scene => launchDeclared({ ...scene, ...await declaredAccounts(scene.directory) });

// The start with the declared `users` and the accounts' `keyFile` that the caller keeps from one start to the next.
export async function launchDeclared({ directory, port, origin, block, users, keyFile }) {
  const config = path.join(directory, 'blabber.json');
  await writeFile(config, JSON.stringify({
    listenHost: '127.0.0.1', listenPort: port, maxConnections: 64, webRoot: null,
    database: ownedDatabase('blabber'),
    auth: { users, reinstatedIds: [], cookieSecure: true, allowedHosts: ['127.0.0.1'], allowedOrigins: [origin], insecureHttpOrigins: [origin],
      accounts: { enabled: true, keyFile, signup: { enabled: false, requireApproval: true, maxUsers: 100 }, enrollment: { enabled: false, ttlSeconds: 86400 },
        issuer: 'Blabber (127.0.0.1)', reservedUsernames: [], sso: block } },
    authReloadMs: 1000,
    limits: { bodyBytes: 8192, recipients: 16, participantsPerRoom: 64, postsPerMinute: 20, duplicateWindowMs: 60000, pullMaxWaitMs: 25000, pullMaxLimit: 50, historyMaxLimit: 100 },
    live: { socketsPerAccount: 32, socketsPerSession: 8, frameBytes: 1024, queuedFrames: 64, queuedBytes: 65536 },
    presenceWindowMs: 60000,
    retention: { defaultDays: 30, sweepIntervalMs: 3600000 },
    administrators: { othersDirect: false },
    indexing: { defaultEnabled: true, allowOptIn: false, allowOptOut: false },
    retrieval: { maxChunkBytes: 8192, embedding: null, maxConcurrent: 2, maxQueued: 8, batchSize: 4, leaseSeconds: 120, pollIntervalMs: 500 },
  }), { mode: 0o600 });
  return { args: ['serve', config], env: { PATH: '/no-path', HOME: directory } };
}

// A request of Blabber's own API as a client that holds the token `secret` makes it: `whoami` answers 200 to a token
// that authenticates.
export const tokenRequest = secret => ({ method: 'GET', path: '/api/v1/whoami', headers: { Authorization: `Bearer ${secret}` }, body: null });

// The fields of the account event that a line of Blabber's output is, null for any other line: Blabber writes an
// account event as one JSON object of its fields on a line of its log, after the service's name.
export const accountEvent = jsonEvents('blabber: ');

// What a start does with an account that was active and holds nothing, once its identity is assigned.
export const unusedAccount = 'deleted';

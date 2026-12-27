// How the smoke run (sso-smoke.mjs) starts Blabber: on the database that the owned PostgreSQL fixture provisioned for
// it (the store of the package's own native check), accounts on with one declared administrator, no web root.
import { writeFile } from 'node:fs/promises';
import path from 'node:path';
import { declaredAccounts, ownedDatabase } from './sso-smoke-accounts.mjs';

export const ready = '/api/v1/health';

export async function launch({ directory, port, origin, block }) {
  const { user, keyFile } = await declaredAccounts(directory);
  const config = path.join(directory, 'blabber.json');
  await writeFile(config, JSON.stringify({
    listenHost: '127.0.0.1', listenPort: port, maxConnections: 64, webRoot: null,
    database: ownedDatabase('blabber'),
    auth: { users: [user], reinstatedIds: [], cookieSecure: true, allowedHosts: ['127.0.0.1'], allowedOrigins: [origin], insecureHttpOrigins: [origin],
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

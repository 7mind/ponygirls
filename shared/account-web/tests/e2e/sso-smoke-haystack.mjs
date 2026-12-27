// How the smoke run (sso-smoke.mjs) starts Haystack: on the database that the owned PostgreSQL fixture provisioned
// for it (the store of the package's own native checks), accounts on with one declared administrator, no web root.
import { writeFile } from 'node:fs/promises';
import path from 'node:path';
import { declaredAccounts, ownedDatabase } from './sso-smoke-accounts.mjs';

export const ready = '/api/v1/health';

export async function launch({ directory, port, origin, block }) {
  const { user, keyFile } = await declaredAccounts(directory);
  const config = path.join(directory, 'haystack.json');
  await writeFile(config, JSON.stringify({
    listenHost: '127.0.0.1', listenPort: port, webRoot: null, authReloadMs: 1000,
    auth: { activityProjectId: 'agent-activity', users: [user],
      accounts: { enabled: true, keyFile, signup: { enabled: false }, enrollment: { enabled: false }, issuer: 'Haystack (127.0.0.1)', sso: block },
      cookieSecure: true, allowedHosts: ['127.0.0.1'], allowedOrigins: [origin], insecureHttpOrigins: [origin], rateLimit: { windowMs: 60000, max: 600 } },
    database: ownedDatabase('haystack'),
    retrieval: { policy: 'operator-approved-metadata-v1', includeMetadata: true, approvedFieldPrefixes: [], maxChunkBytes: 8192, embedding: null,
      maxConcurrent: 2, maxQueued: 8, batchSize: 4 },
  }), { mode: 0o600 });
  return { args: ['serve', config], env: { PATH: '/no-path', HOME: directory } };
}

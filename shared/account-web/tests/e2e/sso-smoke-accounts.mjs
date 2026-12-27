// What the launch data of the services with a store share (sso-smoke-<service>.mjs): the store that the owned
// PostgreSQL fixture provisioned for the service (nix/tests/with-owned-postgres.py; on the host `with-service-postgres`
// of `.#service-test-fixture-tools`), and the declared administrator and key file that the master switch of the
// accounts requires. Nobody signs in as that administrator: its password is random and kept nowhere.
import assert from 'node:assert/strict';
import { pbkdf2, randomBytes } from 'node:crypto';
import { writeFile } from 'node:fs/promises';
import path from 'node:path';
import { promisify } from 'node:util';

const ITERATIONS = 600000;
const SALT_BYTES = 16;
const KEY_BYTES = 32;

// { jdbcUrl, user, passwordFile, limits } of the fixture's database for `service`.
export function ownedDatabase(service) {
  const name = `PONYGIRLS_TEST_DATABASE_${service.toUpperCase()}`;
  const descriptor = process.env[name];
  assert.ok(descriptor !== undefined && descriptor !== '', `${name} is not set: run inside the owned PostgreSQL fixture`);
  return JSON.parse(descriptor);
}

// { user: the declared administrator as the services' `users` take it, keyFile: the accounts' key file }.
export async function declaredAccounts(directory) {
  const salt = randomBytes(SALT_BYTES);
  const key = await promisify(pbkdf2)(randomBytes(KEY_BYTES).toString('base64url'), salt, ITERATIONS, KEY_BYTES, 'sha256');
  const passwordHashFile = path.join(directory, 'operator.pbkdf2');
  await writeFile(passwordHashFile, `pbkdf2-sha256$${ITERATIONS}$${salt.toString('base64')}$${key.toString('base64')}\n`, { mode: 0o600 });
  const keyFile = path.join(directory, 'accounts.key');
  await writeFile(keyFile, randomBytes(KEY_BYTES).toString('base64url'), { mode: 0o600 });
  return { user: { id: 'operator', type: 'human', displayName: 'Operator', enabled: true, login: 'operator', passwordHashFile, tokens: [], admin: true }, keyFile };
}

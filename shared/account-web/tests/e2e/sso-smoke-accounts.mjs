// What the launch data of the services with a store share (sso-smoke-<service>.mjs): the store that the owned
// PostgreSQL fixture provisioned for the service (nix/tests/with-owned-postgres.py; on the host `with-service-postgres`
// of `.#service-test-fixture-tools`), the declared users and key file that the master switch of the accounts
// requires, and the reading of account events that a service writes as JSON.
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

// A declared person as the services' `users` take one, who signs in with the login `id` and `password`; the file of
// the password's hash is made in `directory`.
export async function declaredUser(directory, { id, displayName, admin, password }) {
  const salt = randomBytes(SALT_BYTES);
  const key = await promisify(pbkdf2)(password, salt, ITERATIONS, KEY_BYTES, 'sha256');
  const passwordHashFile = path.join(directory, `${id}.pbkdf2`);
  await writeFile(passwordHashFile, `pbkdf2-sha256$${ITERATIONS}$${salt.toString('base64')}$${key.toString('base64')}\n`, { mode: 0o600 });
  return { id, type: 'human', displayName, enabled: true, login: id, passwordHashFile, tokens: [], admin };
}

// A password that is kept nowhere but where its caller keeps it.
export const randomPassword = () => randomBytes(KEY_BYTES).toString('base64url');

// The accounts' key file, made in `directory`.
export async function accountsKeyFile(directory) {
  const keyFile = path.join(directory, 'accounts.key');
  await writeFile(keyFile, randomBytes(KEY_BYTES).toString('base64url'), { mode: 0o600 });
  return keyFile;
}

// { users: the declared administrator alone, keyFile } for a run in which nobody signs in as a declared user
// (sso-smoke.mjs): the administrator's password is random and kept nowhere.
export async function declaredAccounts(directory) {
  const users = [await declaredUser(directory, { id: 'operator', displayName: 'Operator', admin: true, password: randomPassword() })];
  return { users, keyFile: await accountsKeyFile(directory) };
}

// Reads the account events that a service writes as one JSON object of the event's fields after `mark`, at the start
// of a line of its output: the fields for a line that is one, null for any other line.
export const jsonEvents = mark => line => {
  if (!line.startsWith(`${mark}{`)) return null;
  const fields = JSON.parse(line.slice(mark.length));
  return typeof fields.event === 'string' ? fields : null;
};

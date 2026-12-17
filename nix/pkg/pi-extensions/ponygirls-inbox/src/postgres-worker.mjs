// One connection per InboxStore. The worker receives only a configuration file
// name and query messages, not Pi's credentials or ambient PG* settings.
import { parentPort, workerData } from 'node:worker_threads';
import { closeSync, constants, fstatSync, openSync, readFileSync } from 'node:fs';
import { isAbsolute } from 'node:path';
import { isIP } from 'node:net';
import { Client, DatabaseError } from 'pg';

const MAX_CONFIG = 65536;
const MAX_PASSWORD = 4096;
const MAX_CA = 1024 * 1024;
const CONNECT_TIMEOUT = 2500;
const QUERY_TIMEOUT = 2500;

function file(path, limit, secret) {
  if (typeof path !== 'string' || !isAbsolute(path) || path.includes('\0')) throw new Error('invalid path');
  const fd = openSync(path, constants.O_RDONLY | constants.O_NONBLOCK | (secret ? constants.O_NOFOLLOW : 0));
  try {
    const info = fstatSync(fd);
    if (!info.isFile() || info.size === 0 || info.size > limit || (secret && (info.uid !== process.getuid() || (info.mode & 0o077) !== 0))) {
      throw new Error('invalid file');
    }
    return new TextDecoder('utf-8', { fatal: true }).decode(readFileSync(fd));
  } finally { closeSync(fd); }
}

function settings(configFile) {
  const c = JSON.parse(file(configFile, MAX_CONFIG, false));
  if (!c || Object.keys(c).sort().join() !== 'caFile,database,host,passwordFile,port,user,version' || c.version !== 1) throw new Error('invalid fields');
  const { host, port, user, database, passwordFile, caFile } = c;
  if (typeof host !== 'string' || host.length > 253 || (!isIP(host) && !/^[a-z0-9](?:[a-z0-9.-]*[a-z0-9])?$/i.test(host)) ||
      !Number.isInteger(port) || port < 1 || port > 65535 ||
      ![database, user].every(value => typeof value === 'string' && value.trim() && !/[\x00-\x1f]/.test(value)) ||
      (caFile === null && host !== '127.0.0.1' && host !== '::1')) throw new Error('invalid connection');
  const password = file(passwordFile, MAX_PASSWORD, true).replace(/\r?\n$/, '');
  if (!password || /[\r\n\x00]/.test(password)) throw new Error('invalid password');
  return {
    host, port, user, database, password,
    ssl: caFile === null ? false : { ca: file(caFile, MAX_CA, false), rejectUnauthorized: true },
    application_name: 'pi-inbox', connectionTimeoutMillis: CONNECT_TIMEOUT, statement_timeout: QUERY_TIMEOUT,
    idle_in_transaction_session_timeout: 5000,
    options: '-c search_path=pg_catalog,pi_inbox,pg_temp -c client_encoding=UTF8',
  };
}

// The caller serializes queries. Publish to the port before waking it, including on failure.
function serve({ port, signal, configFile }) {
  let client;
  let connected = false;
  port.on('message', async ({ sql, parameters }) => {
    let reply;
    try {
      if (!client) {
        client = new Client(settings(configFile));
        client.on('error', () => { connected = false; });
        client.on('end', () => { connected = false; });
        await client.connect();
        connected = true;
      }
      if (!connected) throw new Error('lost connection');
      const result = await client.query(sql, parameters);
      reply = { rows: Array.isArray(result) ? result.at(-1).rows : result.rows };
    } catch (error) {
      // Do not forward values, SQL, file paths, server messages or error causes from the driver.
      // ErrorResponse may precede ReadyForQuery by a whole network packet.
      // A rejected statement still needs ROLLBACK on that very connection.
      const rejected = connected && error instanceof DatabaseError && error.severity === 'ERROR';
      reply = { error: !client ? 'configuration' : rejected ? error.code : 'connection' };
    }
    port.postMessage(reply);
    Atomics.store(signal, 0, 1);
    Atomics.notify(signal, 0);
  });
}

if (parentPort === null) throw new Error('PostgreSQL worker requires its parent');
serve(workerData);

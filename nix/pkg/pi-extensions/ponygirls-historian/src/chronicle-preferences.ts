import { readJsonPreferences, writeJsonPreferences } from '@ponygirls/pi-settings';
import { isIP } from 'node:net';
import { dirname, isAbsolute, join, resolve } from 'node:path';
import { exactObject, object, text } from './model.ts';
import { acquireSettingsLock } from './store.ts';

export interface ChroniclePreferencesValue {
  /** The global upload switch; null while it is not set, which a file says by leaving `enabled` out. */
  enabled: boolean | null;
  endpoint: string;
  tokenFile: string;
  collectorNamespace: string;
  tokenHash: string | null;
}

const MAX_ENDPOINT_CHARS = 4096;
const MAX_TOKEN_PATH_CHARS = 4096;
const MAX_NAMESPACE_CHARS = 256;
const DESTINATION_FIELDS = ['endpoint', 'tokenFile', 'collectorNamespace'] as const;
const VALUE_FIELDS = ['enabled', ...DESTINATION_FIELDS, 'tokenHash'] as const;
const UNSET_SWITCH_FIELDS = [...DESTINATION_FIELDS, 'tokenHash'] as const;

/** Whether the destination names an endpoint, a token file and a collector namespace. */
export function chronicleDestinationComplete(value: ChroniclePreferencesValue): boolean {
  return DESTINATION_FIELDS.every(field => value[field] !== '');
}

export function normalizeChronicleEndpoint(value: string): string {
  if (typeof value !== 'string' || value.length > MAX_ENDPOINT_CHARS || /[\x00-\x20\x7f\\]/.test(value)) throw new Error('Invalid Chronicle endpoint');
  const parts = /^(https?):\/\/([^/?#]+)(\/[^?#]*)?$/i.exec(value);
  if (parts === null || parts[2].includes('@') || (parts[3] !== undefined && parts[3] !== '/' && parts[3] !== '/api/ingest')) throw new Error('Chronicle endpoint must be an origin or /api/ingest URL without credentials, query or fragment');
  let endpoint: URL;
  try { endpoint = new URL(value); }
  catch { throw new Error('Invalid Chronicle endpoint'); }
  const loopback = endpoint.hostname === 'localhost' || endpoint.hostname === '[::1]' || (isIP(endpoint.hostname) === 4 && endpoint.hostname.startsWith('127.'));
  if (endpoint.protocol !== 'https:' && (endpoint.protocol !== 'http:' || !loopback)) throw new Error('Chronicle endpoint requires HTTPS or loopback HTTP');
  return `${endpoint.origin}/api/ingest`;
}

function checkedString(value: unknown, name: string): string {
  if (typeof value !== 'string') throw new Error(`Chronicle ${name} must be a string`);
  return value;
}
function checkedValue(raw: unknown): ChroniclePreferencesValue {
  const value = exactObject(raw, VALUE_FIELDS);
  const enabled = value.enabled;
  if (enabled !== null && typeof enabled !== 'boolean') throw new Error('Chronicle enabled must be a boolean or null');
  const rawEndpoint = checkedString(value.endpoint, 'endpoint');
  const endpoint = rawEndpoint === '' ? '' : normalizeChronicleEndpoint(rawEndpoint);
  const tokenFile = checkedString(value.tokenFile, 'token file');
  if (tokenFile !== '') {
    text(tokenFile, 'Chronicle token file', MAX_TOKEN_PATH_CHARS);
    if (!isAbsolute(tokenFile)) throw new Error('Chronicle token file must be absolute');
    const normalized = resolve(tokenFile);
    if (normalized === '/nix/store' || normalized.startsWith('/nix/store/')) throw new Error('Chronicle token file must be outside /nix/store');
  }
  const collectorNamespace = checkedString(value.collectorNamespace, 'collector namespace');
  if (collectorNamespace !== '') text(collectorNamespace, 'Chronicle collector namespace', MAX_NAMESPACE_CHARS);
  if (!collectorNamespace.isWellFormed()) throw new Error('Chronicle collector namespace must contain Unicode scalar values');
  const tokenHash = value.tokenHash;
  if (tokenHash !== null && (typeof tokenHash !== 'string' || !/^[a-f0-9]{64}$/.test(tokenHash))) throw new Error('Chronicle token hash must be null or a lowercase SHA-256 digest');
  if (enabled === true && (endpoint === '' || tokenFile === '' || collectorNamespace === '' || tokenHash === null)) throw new Error('Chronicle ON requires a complete destination and a token fingerprint');
  return { enabled, endpoint, tokenFile, collectorNamespace, tokenHash };
}
function checkedLocal(raw: unknown): ChroniclePreferencesValue {
  const switched = Object.hasOwn(object(raw), 'enabled');
  const value = exactObject(raw, ['version', ...(switched ? VALUE_FIELDS : UNSET_SWITCH_FIELDS)]);
  if (value.version !== 1) throw new Error('Invalid Chronicle preferences version');
  const { version: _version, ...preferences } = value;
  if (switched && typeof preferences.enabled !== 'boolean') throw new Error('Chronicle enabled must be a boolean');
  return checkedValue({ enabled: null, ...preferences });
}
function checkedManaged(raw: unknown): ChroniclePreferencesValue {
  const value = exactObject(raw, ['version', ...DESTINATION_FIELDS]);
  if (value.version !== 1) throw new Error('Invalid Chronicle managed defaults version');
  const { version: _version, ...destination } = value;
  const preferences = checkedValue({ enabled: null, ...destination, tokenHash: null });
  if (DESTINATION_FIELDS.some(field => preferences[field] === '')) throw new Error('Chronicle managed defaults require a complete destination');
  return preferences;
}
function synchronousResult<T>(value: T): T {
  if (value !== null && (typeof value === 'object' || typeof value === 'function') && 'then' in value && typeof value.then === 'function') {
    void Promise.resolve(value).catch(() => undefined);
    throw new Error('Chronicle preference transactions require synchronous callbacks; any completed side effects are not rolled back');
  }
  return value;
}

export class ChroniclePreferences {
  readonly path: string;
  constructor(path: string) { this.path = path; }
  read(): ChroniclePreferencesValue {
    const local = readJsonPreferences<ChroniclePreferencesValue | null>(this.path, () => null, checkedLocal, 'Historian Chronicle preferences');
    if (local !== null) return local;
    return readJsonPreferences(join(dirname(this.path), 'historian-chronicle-defaults.json'),
      () => ({ enabled: null, endpoint: '', tokenFile: '', collectorNamespace: '', tokenHash: null }), checkedManaged, 'Historian Chronicle managed defaults');
  }
  withSnapshot<T>(use: (current: ChroniclePreferencesValue) => T): T {
    return this.withTransaction(current => use(current));
  }
  /** Runs `use` under the Chronicle lock over the settings read there; `write` stores checked settings while `use` runs. */
  withTransaction<T>(use: (current: ChroniclePreferencesValue, write: (next: ChroniclePreferencesValue) => void) => T): T {
    const release = acquireSettingsLock(join(dirname(this.path), 'historian'), 'chronicle-preferences', 'Chronicle');
    let active = true;
    try {
      return synchronousResult(use(this.read(), raw => {
        if (!active) throw new Error('Chronicle preference transaction is no longer active');
        const { enabled, ...rest } = checkedValue(raw);
        writeJsonPreferences(this.path, { version: 1, ...(enabled === null ? {} : { enabled }), ...rest });
      }));
    } finally { active = false; release(); }
  }
  update(change: (current: ChroniclePreferencesValue) => ChroniclePreferencesValue): void {
    this.withTransaction((current, write) => write(synchronousResult(change(current))));
  }
}

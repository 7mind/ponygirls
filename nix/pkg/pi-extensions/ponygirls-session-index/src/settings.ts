import { closeSync, constants, fstatSync, lstatSync, openSync, readSync, rmSync, type Stats } from 'node:fs';
import { dirname, join } from 'node:path';
import { CONFIG_DIR_NAME, type ExtensionAPI } from '@earendil-works/pi-coding-agent';
import { FileProjectTogglePreferenceStore, FileTogglePreferenceStore, SharedScopedToggleConfiguration, writeJsonPreferences, type ToggleOverrideStore } from '@ponygirls/pi-settings';
import { DEFAULT_SETTING, isSetting, type Setting } from './setting.ts';

// The two settings of the session index: how a session reads them, and the one write of each that the settings
// pane makes.

/** The switch `Session index`: off unless a session, a trusted project or the account says otherwise. */
export const SWITCH_DEFAULT = false;
/** The file of the switch, in the agent directory (the account) and in a project's configuration directory. */
export const SWITCH_FILE = 'session-index.json';
/** The type of the session entry that holds the switch of one session. */
export const SWITCH_ENTRY = 'ponygirls.session-index.setting';
/** The file of the account's setting `Activity indexed`, in the agent directory. */
export const INDEXED_FILE = 'session-index-activity.json';
const INDEXED_VERSION = 1;
/** The most a file of either setting may hold. Each is one small object; a longer file is not read. */
export const SETTINGS_FILE_MAX_BYTES = 64 * 1024;
const NOT_THERE = 'ENOENT';

/** The bytes of a settings file, or null where nothing is at the path. Read in one bounded step that cannot
 *  wait: a path that is no regular file (a pipe without a writer would hold a read for ever) and a file longer
 *  than `SETTINGS_FILE_MAX_BYTES` are refused, and nothing of them is read. A link is followed. */
function settingsFileText(path: string): string | null {
  let descriptor: number;
  try {
    descriptor = openSync(path, constants.O_RDONLY | constants.O_NONBLOCK);
  } catch (error) {
    if ((error as NodeJS.ErrnoException).code === NOT_THERE) return null;
    throw error;
  }
  try {
    const status = fstatSync(descriptor);
    if (!status.isFile()) throw new Error(`${path} is not a regular file`);
    if (status.size > SETTINGS_FILE_MAX_BYTES) throw new Error(`${path} is longer than ${SETTINGS_FILE_MAX_BYTES} bytes`);
    const bytes = Buffer.alloc(SETTINGS_FILE_MAX_BYTES + 1);
    let length = 0;
    for (let read = -1; read !== 0 && length <= SETTINGS_FILE_MAX_BYTES; length += read) read = readSync(descriptor, bytes, length, bytes.length - length, length);
    // It grew while it was read.
    if (length > SETTINGS_FILE_MAX_BYTES) throw new Error(`${path} is longer than ${SETTINGS_FILE_MAX_BYTES} bytes`);
    return bytes.toString('utf8', 0, length);
  } finally {
    closeSync(descriptor);
  }
}

/** Refuses a settings file that the shared reader, which reads a path whole, could not read in a bounded step. */
function checkBounded(path: string): void { settingsFileText(path); }

/** Refuses a project's file that is not a file of the project: its configuration directory must be a directory
 *  and the file a file, neither of them a link to somewhere else, as the Historian asks of its own. A project
 *  without the directory or the file has none. */
function checkProjectFile(path: string): void {
  const checks: ReadonlyArray<readonly [string, string, (status: Stats) => boolean]> = [
    ['directory', dirname(path), (status) => status.isDirectory()], ['file', path, (status) => status.isFile()]];
  for (const [what, entry, real] of checks) {
    let status: Stats;
    try { status = lstatSync(entry); } catch (error) { if ((error as NodeJS.ErrnoException).code === 'ENOENT') return; throw error; }
    if (status.isSymbolicLink() || !real(status)) throw new Error(`The project's ${what} of the session index's switch must be a real ${what}: ${entry}`);
  }
}

/** The project's file of the switch, read and written only where it is the project's own. */
function projectStore(path: string): ToggleOverrideStore {
  const store = new FileProjectTogglePreferenceStore(path);
  return {
    path,
    readOverrides: () => { checkProjectFile(path); checkBounded(path); return store.readOverrides(); },
    writeOverrides: (value) => { checkProjectFile(path); store.writeOverrides(value); },
  };
}

/** The account's file of the switch, read only where it can be read in a bounded step. */
function accountStore(path: string): ToggleOverrideStore {
  const store = new FileTogglePreferenceStore(path, SWITCH_DEFAULT);
  return {
    path,
    readOverrides: () => { checkBounded(path); return store.readOverrides(); },
    writeOverrides: (value) => { store.writeOverrides(value); },
  };
}

/** The switch with its three scopes, as the shared settings read them: a session's entry before a trusted
 *  project's file before the account's file. An untrusted project's file is never opened. */
export function sessionIndexSwitch(pi: Pick<ExtensionAPI, 'appendEntry'>, agentDirectory: string): SharedScopedToggleConfiguration {
  return new SharedScopedToggleConfiguration(pi, {
    defaultEnabled: SWITCH_DEFAULT, filename: SWITCH_FILE, projectDirectory: CONFIG_DIR_NAME, customType: SWITCH_ENTRY,
    global: accountStore(join(agentDirectory, SWITCH_FILE)),
    projectStore,
  });
}

/** What the account's file says the index holds: `{ "version": 1, "indexed": <one of SETTINGS> }`; null where
 *  no file is there. A file of another form is a fault, not the default. */
export function savedIndexedSetting(agentDirectory: string): Setting | null {
  const path = join(agentDirectory, INDEXED_FILE);
  const text = settingsFileText(path);
  if (text === null) return null;
  try {
    const value: unknown = JSON.parse(text);
    if (typeof value !== 'object' || value === null || Array.isArray(value)) throw new Error('Expected an object');
    const fields = value as Readonly<Record<string, unknown>>;
    if (fields.version !== INDEXED_VERSION) throw new Error(`Expected version ${INDEXED_VERSION}`);
    if (!isSetting(fields.indexed)) throw new Error('Expected indexed to be one of the values of the setting');
    return fields.indexed;
  } catch (error) {
    throw new Error(`Invalid session index setting in ${path}: ${String(error)}`);
  }
}

/** What the account has the index hold: what its file says, or the default where the file is not there. */
export function indexedSetting(agentDirectory: string): Setting {
  const saved = savedIndexedSetting(agentDirectory);
  return saved === null ? DEFAULT_SETTING : saved;
}

/** The account's file as the settings pane needs it: what it says, and whether the path is a link. */
export interface IndexedPlace {
  readonly read: { readonly kind: 'set'; readonly value: Setting } | { readonly kind: 'absent' } | { readonly kind: 'faulty'; readonly reason: string };
  /** A symbolic link is the host's (Home Manager links files into the Nix store): it is read through and never written. */
  readonly link: boolean;
}

/** Nothing is thrown: what cannot be asked of the path is the reading's reason. */
export function indexedPlace(agentDirectory: string): IndexedPlace {
  let link = false;
  try {
    const status = lstatSync(join(agentDirectory, INDEXED_FILE), { throwIfNoEntry: false });
    link = status !== undefined && status.isSymbolicLink();
    const saved = savedIndexedSetting(agentDirectory);
    return { read: saved === null ? { kind: 'absent' } : { kind: 'set', value: saved }, link };
  } catch (error) {
    return { read: { kind: 'faulty', reason: error instanceof Error ? error.message : String(error) }, link };
  }
}

/** Makes the account's file say `setting`, or removes it for null. The file is written beside the path and
 *  renamed over it. A symbolic link at the path is neither replaced nor removed nor written through: this
 *  throws. The link is asked for just before the write, which is not one step with it. */
export function writeIndexedSetting(agentDirectory: string, setting: Setting | null): void {
  const path = join(agentDirectory, INDEXED_FILE);
  const status = lstatSync(path, { throwIfNoEntry: false });
  if (status !== undefined && status.isSymbolicLink()) throw new Error(`${INDEXED_FILE} is a symbolic link, which the host's configuration sets: it is not written`);
  if (setting === null) rmSync(path, { force: true });
  else writeJsonPreferences(path, { version: INDEXED_VERSION, indexed: setting });
}

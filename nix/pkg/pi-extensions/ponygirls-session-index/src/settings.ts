import { join } from 'node:path';
import { CONFIG_DIR_NAME, type ExtensionAPI } from '@earendil-works/pi-coding-agent';
import { FileProjectTogglePreferenceStore, FileTogglePreferenceStore, SharedScopedToggleConfiguration, readJsonPreferences } from '@ponygirls/pi-settings';
import { DEFAULT_SETTING, isSetting, type Setting } from './setting.ts';

// The two settings of the session index. This unit reads them; the pane that writes them is not built yet.

/** The switch `Session index`: off unless a session, a trusted project or the account says otherwise. */
export const SWITCH_DEFAULT = false;
/** The file of the switch, in the agent directory (the account) and in a project's configuration directory. */
export const SWITCH_FILE = 'session-index.json';
/** The type of the session entry that holds the switch of one session. */
export const SWITCH_ENTRY = 'ponygirls.session-index.setting';
/** The file of the account's setting `Activity indexed`, in the agent directory. */
export const INDEXED_FILE = 'session-index-activity.json';
const INDEXED_VERSION = 1;

/** The switch with its three scopes, as the shared settings read them: a session's entry before a trusted
 *  project's file before the account's file. An untrusted project's file is never opened. */
export function sessionIndexSwitch(pi: Pick<ExtensionAPI, 'appendEntry'>, agentDirectory: string): SharedScopedToggleConfiguration {
  return new SharedScopedToggleConfiguration(pi, {
    defaultEnabled: SWITCH_DEFAULT, filename: SWITCH_FILE, projectDirectory: CONFIG_DIR_NAME, customType: SWITCH_ENTRY,
    global: new FileTogglePreferenceStore(join(agentDirectory, SWITCH_FILE), SWITCH_DEFAULT),
    projectStore: (path) => new FileProjectTogglePreferenceStore(path),
  });
}

/** What the account has the index hold: `{ "version": 1, "indexed": <one of SETTINGS> }`, or the default where
 *  the file is not there. A file of another form is a fault, not the default. */
export function indexedSetting(agentDirectory: string): Setting {
  return readJsonPreferences(join(agentDirectory, INDEXED_FILE), () => DEFAULT_SETTING, (value) => {
    if (typeof value !== 'object' || value === null || Array.isArray(value)) throw new Error('Expected an object');
    const fields = value as Readonly<Record<string, unknown>>;
    if (fields.version !== INDEXED_VERSION) throw new Error(`Expected version ${INDEXED_VERSION}`);
    if (!isSetting(fields.indexed)) throw new Error('Expected indexed to be one of the values of the setting');
    return fields.indexed;
  }, 'session index setting');
}

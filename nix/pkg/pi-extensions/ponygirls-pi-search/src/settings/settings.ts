import { join } from 'node:path';
import { checkedConfiguration, type EmbeddingConfiguration } from '../embedding/configuration.ts';
import { EmbeddingError } from '../embedding/errors.ts';
import { utf8Text } from '../embedding/exchange.ts';
import { JsonNumber, JsonObject, readJson, type JsonValue } from '../embedding/json.ts';
import { SearchSettingsError, type SearchSettingsFault, type SettingsMember, type SettingsObject } from './errors.ts';

/** The file of the settings in Pi's agent directory. Home Manager writes it from `programs.pi.search.embedding`
 *  (`nix/hm/pi.nix`), and only when that option is set. */
export const SEARCH_SETTINGS_FILE = 'search-defaults.json';
export const SEARCH_SETTINGS_VERSION = 1;
/** The most bytes of the settings file that are taken for settings. */
export const MAX_SEARCH_SETTINGS_BYTES = 65_536;

/** What a host's configuration says about the search engine. */
export interface SearchSettings {
  /** The embedding service; null when the settings file is absent, and only then. */
  readonly embedding: EmbeddingConfiguration | null;
}

/** The first `limit` bytes of the file at `path`, all of a file that has fewer. null when nothing is at the path,
 *  not even a link, and only then. It rejects for whatever is there and cannot be read. */
export type SettingsFileReader = (path: string, limit: number) => Promise<Uint8Array | null>;

/** Everything the reader of the settings touches outside itself. */
export interface SearchSettingsDependencies {
  readonly readFileHead: SettingsFileReader;
}

const FILE_MEMBERS: readonly SettingsMember[] = ['version', 'embedding'];
const EMBEDDING_MEMBERS: readonly SettingsMember[] = [
  'operationUrl', 'credentialFile', 'manifestUrl',
  'model', 'revision', 'dimensions', 'sendDimensions', 'queryPrefix', 'documentPrefix', 'normalization',
  'deadlineMs', 'maxBatch', 'maxInputBytes', 'maxRequestBytes', 'maxResponseBytes',
];
const DIGITS_ONLY = /^[0-9]+$/;

function refuse(fault: SearchSettingsFault): never {
  throw new SearchSettingsError(fault);
}

function objectOf(value: JsonValue, object: SettingsObject): JsonObject {
  return value instanceof JsonObject ? value : refuse({ kind: 'not-an-object', object });
}

/** Throws for an object that holds another member than those of `known`. */
function refuseUnknownMembers(value: JsonObject, object: SettingsObject, known: readonly SettingsMember[]): void {
  const names: readonly string[] = known;
  for (const name of value.members.keys()) {
    if (!names.includes(name)) refuse({ kind: 'unknown-member', object });
  }
}

function memberOf(object: JsonObject, member: SettingsMember): JsonValue {
  const value = object.members.get(member);
  return value === undefined ? refuse({ kind: 'missing-member', member }) : value;
}

/** A whole number as Nix writes one: in digits only, and one that a number of JavaScript holds exactly. */
function wholeOf(value: JsonValue, member: SettingsMember): number {
  if (!(value instanceof JsonNumber) || !DIGITS_ONLY.test(value.source)) return refuse({ kind: 'member-kind', member });
  const whole = Number(value.source);
  return Number.isSafeInteger(whole) ? whole : refuse({ kind: 'member-kind', member });
}

function textOf(value: JsonValue, member: SettingsMember): string {
  return typeof value === 'string' ? value : refuse({ kind: 'member-kind', member });
}

function truthOf(value: JsonValue, member: SettingsMember): boolean {
  return typeof value === 'boolean' ? value : refuse({ kind: 'member-kind', member });
}

/** The value of a member that may be stated as null. */
function statedOrNull<Value>(object: JsonObject, member: SettingsMember, read: (value: JsonValue, member: SettingsMember) => Value): Value | null {
  const value = memberOf(object, member);
  return value === null ? null : read(value, member);
}

function embeddingOf(embedding: JsonObject): EmbeddingConfiguration {
  return {
    operationUrl: textOf(memberOf(embedding, 'operationUrl'), 'operationUrl'),
    credentialFile: textOf(memberOf(embedding, 'credentialFile'), 'credentialFile'),
    manifestUrl: statedOrNull(embedding, 'manifestUrl', textOf),
    model: statedOrNull(embedding, 'model', textOf),
    revision: statedOrNull(embedding, 'revision', textOf),
    dimensions: statedOrNull(embedding, 'dimensions', wholeOf),
    sendDimensions: statedOrNull(embedding, 'sendDimensions', truthOf),
    queryPrefix: statedOrNull(embedding, 'queryPrefix', textOf),
    documentPrefix: statedOrNull(embedding, 'documentPrefix', textOf),
    normalization: statedOrNull(embedding, 'normalization', textOf),
    deadlineMs: wholeOf(memberOf(embedding, 'deadlineMs'), 'deadlineMs'),
    maxBatch: wholeOf(memberOf(embedding, 'maxBatch'), 'maxBatch'),
    maxInputBytes: wholeOf(memberOf(embedding, 'maxInputBytes'), 'maxInputBytes'),
    maxRequestBytes: wholeOf(memberOf(embedding, 'maxRequestBytes'), 'maxRequestBytes'),
    maxResponseBytes: wholeOf(memberOf(embedding, 'maxResponseBytes'), 'maxResponseBytes'),
  };
}

/** The settings a document states, else throws `SearchSettingsError`. */
function settingsOf(text: string): SearchSettings {
  const reading = readJson(text);
  if (reading.kind === 'not-json') return refuse({ kind: 'not-json' });
  const file = objectOf(reading.value, 'file');
  // The version first: a file of another version may hold other members, and is refused as what it is. It is
  // compared as it is written, so that a version too large for a number is another version too.
  const version = memberOf(file, 'version');
  if (!(version instanceof JsonNumber) || !DIGITS_ONLY.test(version.source)) return refuse({ kind: 'member-kind', member: 'version' });
  if (version.source !== String(SEARCH_SETTINGS_VERSION)) return refuse({ kind: 'another-version', supported: SEARCH_SETTINGS_VERSION });
  refuseUnknownMembers(file, 'file', FILE_MEMBERS);
  const stated = objectOf(memberOf(file, 'embedding'), 'embedding');
  refuseUnknownMembers(stated, 'embedding', EMBEDDING_MEMBERS);
  const embedding = embeddingOf(stated);
  try {
    // What `embeddingService` checks of a configuration before it gives a service.
    checkedConfiguration(embedding);
  } catch (error) {
    if (error instanceof EmbeddingError) return refuse({ kind: 'configuration-refused', failure: error.reason });
    throw error;
  }
  return { embedding };
}

/** What `search-defaults.json` in `agentDirectory` says. Without that file there is no embedding service
 *  (`embedding` is null); that is the one case of none. A file that is there and cannot be read, is no JSON, is of
 *  another version, lacks a member, holds a member that is not known or one of another kind, or states a
 *  configuration that `embeddingService` refuses is a `SearchSettingsError`, which names the fault and holds
 *  nothing that the file wrote. The reader reads this one file, makes no request and does not open the credential
 *  file. */
export async function readSearchSettings(agentDirectory: string, dependencies: SearchSettingsDependencies): Promise<SearchSettings> {
  let head: Uint8Array | null;
  try {
    head = await dependencies.readFileHead(join(agentDirectory, SEARCH_SETTINGS_FILE), MAX_SEARCH_SETTINGS_BYTES + 1);
  } catch {
    return refuse({ kind: 'unreadable' });
  }
  if (head === null) return { embedding: null };
  if (head.length > MAX_SEARCH_SETTINGS_BYTES) return refuse({ kind: 'too-large', maxBytes: MAX_SEARCH_SETTINGS_BYTES });
  const text = utf8Text(head);
  return text === null ? refuse({ kind: 'not-json' }) : settingsOf(text);
}

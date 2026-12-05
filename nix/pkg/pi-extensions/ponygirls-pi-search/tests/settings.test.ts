// The reader of the search settings: the one case of no service, every fault with its own reason and without a
// content of the file, what it reads through Node's file system, and the files that the evaluation of the Home
// Manager module produced.
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { mkdirSync, mkdtempSync, readdirSync, readFileSync, rmSync, symlinkSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import test from 'node:test';
import { inspect } from 'node:util';
import {
  embeddingService, nodeEmbeddingDependencies, nodeSearchSettingsDependencies, readSearchSettings, MAX_SEARCH_SETTINGS_BYTES,
  SearchSettingsError, SEARCH_SETTINGS_FILE, SEARCH_SETTINGS_VERSION,
  type EmbeddingConfiguration, type SearchSettingsDependencies, type SearchSettingsFault, type SettingsMember,
} from '../src/index.ts';
import { declaredConfiguration, reportedConfiguration, NEVER_ABORTED } from './embedding-support.ts';

const AGENT_DIRECTORY = '/agent';
const SETTINGS_PATH = `${AGENT_DIRECTORY}/${SEARCH_SETTINGS_FILE}`;
/** A text that is in every value a test file states and in no message of the reader. */
const MARK = 'q7zk3w9v';
const MARKED_REPORTED = reportedConfiguration({
  operationUrl: `http://embedding.test:8000/${MARK}/v1/embeddings`, manifestUrl: `http://embedding.test:8000/${MARK}/manifest`,
  credentialFile: `/credentials/${MARK}`,
});
const MARKED_DECLARED = declaredConfiguration({
  operationUrl: `http://embedding.test:8000/${MARK}/v1/embeddings`, credentialFile: `/credentials/${MARK}`,
  model: `model-${MARK}`, revision: `revision-${MARK}`, queryPrefix: `query ${MARK}: `, documentPrefix: `document ${MARK}: `,
});
const EMBEDDING_MEMBERS = Object.keys(MARKED_REPORTED) as SettingsMember[];
const NULLABLE_MEMBERS: readonly SettingsMember[] = ['manifestUrl', 'model', 'revision', 'dimensions', 'sendDimensions', 'queryPrefix', 'documentPrefix', 'normalization'];

type Members = Readonly<Record<string, unknown>>;

function fileOf(embedding: unknown): string {
  return JSON.stringify({ version: SEARCH_SETTINGS_VERSION, embedding });
}

/** Dependencies whose file is `bytes` (null: nothing is there), and the paths that were asked for. */
function holding(bytes: Uint8Array | null): { readonly dependencies: SearchSettingsDependencies; readonly asked: string[] } {
  const asked: string[] = [];
  return {
    asked,
    dependencies: {
      readFileHead: async (path, limit) => {
        asked.push(path);
        return bytes === null ? null : bytes.subarray(0, limit);
      },
    },
  };
}

function holdingText(text: string): SearchSettingsDependencies {
  return holding(new TextEncoder().encode(text)).dependencies;
}

/** Everything a thrown value shows of itself. */
function shownBy(error: SearchSettingsError): string {
  return [inspect(error, { depth: null, showHidden: true }), String(error.stack), error.message, JSON.stringify(error.reason)].join('\n');
}

/** The error a reading ends with. Nothing of it may hold the mark of the file's values. */
async function errorOf(reading: Promise<unknown>): Promise<SearchSettingsError> {
  try {
    await reading;
  } catch (error) {
    assert.ok(error instanceof SearchSettingsError, `not a SearchSettingsError: ${inspect(error)}`);
    assert.ok(!shownBy(error).includes(MARK), 'a fault holds a content of the file');
    return error;
  }
  return assert.fail('the reading did not fail');
}

async function faultOf(reading: Promise<unknown>): Promise<SearchSettingsFault> {
  return (await errorOf(reading)).reason;
}

function faultOfText(text: string): Promise<SearchSettingsFault> {
  return faultOf(readSearchSettings(AGENT_DIRECTORY, holdingText(text)));
}

/** Runs `body` with a directory of its own, which is removed afterwards. */
async function withDirectory(body: (directory: string) => Promise<void>): Promise<void> {
  const directory = mkdtempSync(join(tmpdir(), 'pi-search-settings-'));
  try { await body(directory); } finally { rmSync(directory, { recursive: true, force: true }); }
}

test('without the file there is no embedding service, and that file alone is asked for', async () => {
  const { dependencies, asked } = holding(null);
  assert.deepEqual(await readSearchSettings(AGENT_DIRECTORY, dependencies), { embedding: null });
  assert.deepEqual(asked, [SETTINGS_PATH]);
});

test('a file of each kind of identity gives the members it states, which the client accepts', async () => {
  for (const configuration of [MARKED_REPORTED, MARKED_DECLARED]) {
    const { dependencies, asked } = holding(new TextEncoder().encode(fileOf(configuration)));
    const settings = await readSearchSettings(AGENT_DIRECTORY, dependencies);
    assert.deepEqual(settings, { embedding: configuration });
    assert.deepEqual(asked, [SETTINGS_PATH]);
    assert.ok(settings.embedding !== null);
    embeddingService(settings.embedding, nodeEmbeddingDependencies());
  }
});

test('a file that cannot be read is refused as unreadable and not taken for none', async () => {
  const dependencies: SearchSettingsDependencies = { readFileHead: async () => { throw new Error(`no permission for ${MARK}`); } };
  assert.deepEqual(await faultOf(readSearchSettings(AGENT_DIRECTORY, dependencies)), { kind: 'unreadable' });
});

test('a file above the bound is refused, and one of exactly the bound is read', async () => {
  const padded = (length: number): string => {
    const file = fileOf(MARKED_REPORTED);
    return file + ' '.repeat(length - file.length);
  };
  assert.deepEqual(await faultOfText(padded(MAX_SEARCH_SETTINGS_BYTES + 1)), { kind: 'too-large', maxBytes: MAX_SEARCH_SETTINGS_BYTES });
  assert.deepEqual(await readSearchSettings(AGENT_DIRECTORY, holdingText(padded(MAX_SEARCH_SETTINGS_BYTES))), { embedding: MARKED_REPORTED });
});

test('bytes that are no JSON document in UTF-8 are refused as such', async () => {
  const whole = fileOf(MARKED_REPORTED);
  for (const text of ['', whole.slice(0, whole.length - 1), `${whole}${MARK}`, `\uFEFF${whole}`]) {
    assert.deepEqual(await faultOfText(text), { kind: 'not-json' }, text.slice(0, 16));
  }
  const notUtf8 = Uint8Array.of(...new TextEncoder().encode(whole.slice(0, whole.length - 1)), 0xff, 0x7d);
  assert.deepEqual(await faultOf(readSearchSettings(AGENT_DIRECTORY, holding(notUtf8).dependencies)), { kind: 'not-json' });
});

test('a document or an embedding that is no object is refused with the object it should be', async () => {
  for (const text of [`["${MARK}"]`, `"${MARK}"`, 'null', '1']) {
    assert.deepEqual(await faultOfText(text), { kind: 'not-an-object', object: 'file' }, text);
  }
  for (const embedding of [null, MARK, [MARK], 1, true]) {
    assert.deepEqual(await faultOfText(fileOf(embedding)), { kind: 'not-an-object', object: 'embedding' }, inspect(embedding));
  }
});

test('a file of another version is refused as that, whatever else it holds', async () => {
  for (const version of [0, 2, 10]) {
    for (const rest of [{ embedding: MARKED_REPORTED }, { embedding: MARKED_REPORTED, [`added-${MARK}`]: MARK }, {}]) {
      assert.deepEqual(await faultOfText(JSON.stringify({ version, ...rest })), { kind: 'another-version', supported: SEARCH_SETTINGS_VERSION });
    }
  }
});

test('a version written in digits that no number holds exactly is another version, and is not shown', async () => {
  for (const version of ['9007199254740992', '73919255199007199254740993', `1${'0'.repeat(400)}`]) {
    const text = `{"version":${version},"embedding":${JSON.stringify(MARKED_REPORTED)}}`;
    const error = await errorOf(readSearchSettings(AGENT_DIRECTORY, holdingText(text)));
    assert.deepEqual(error.reason, { kind: 'another-version', supported: SEARCH_SETTINGS_VERSION });
    assert.ok(!shownBy(error).includes(version.slice(0, 8)), 'the fault shows the version of the file');
  }
});

test('a version that is no whole number written in digits is refused by its kind', async () => {
  for (const version of ['"1"', '1.0', '1e0', '-1', 'true', 'null']) {
    const text = `{"version":${version},"embedding":${JSON.stringify(MARKED_REPORTED)}}`;
    assert.deepEqual(await faultOfText(text), { kind: 'member-kind', member: 'version' }, version);
  }
});

test('each member that is missing is refused under its name', async () => {
  assert.deepEqual(await faultOfText(JSON.stringify({ embedding: MARKED_REPORTED })), { kind: 'missing-member', member: 'version' });
  assert.deepEqual(await faultOfText(JSON.stringify({ version: SEARCH_SETTINGS_VERSION })), { kind: 'missing-member', member: 'embedding' });
  assert.equal(EMBEDDING_MEMBERS.length, 15);
  for (const configuration of [MARKED_REPORTED, MARKED_DECLARED]) {
    for (const member of EMBEDDING_MEMBERS) {
      const { [member]: _removed, ...rest } = configuration as unknown as Members;
      assert.deepEqual(await faultOfText(fileOf(rest)), { kind: 'missing-member', member }, member);
    }
  }
});

test('a member that the reader does not know is refused with the object that holds it, and without its name', async () => {
  const unknownInFile = JSON.stringify({ version: SEARCH_SETTINGS_VERSION, embedding: MARKED_REPORTED, [`added-${MARK}`]: MARK });
  assert.deepEqual(await faultOfText(unknownInFile), { kind: 'unknown-member', object: 'file' });
  for (const configuration of [MARKED_REPORTED, MARKED_DECLARED]) {
    assert.deepEqual(await faultOfText(fileOf({ ...configuration, [`added-${MARK}`]: MARK })), { kind: 'unknown-member', object: 'embedding' });
  }
});

test('each member of another kind than its own is refused under its name', async () => {
  const otherKinds = (value: unknown): readonly unknown[] => {
    const marked = `${MARK}`;
    if (typeof value === 'string') return [7, true, [marked], { marked }];
    if (typeof value === 'boolean') return [marked, 0, 1, [marked]];
    return [marked, true, [7], `${String(value)}`];
  };
  for (const member of EMBEDDING_MEMBERS) {
    for (const other of otherKinds((MARKED_DECLARED as unknown as Members)[member] ?? (MARKED_REPORTED as unknown as Members)[member])) {
      assert.deepEqual(await faultOfText(fileOf({ ...MARKED_DECLARED, manifestUrl: MARKED_REPORTED.manifestUrl, [member]: other })), { kind: 'member-kind', member }, `${member} as ${inspect(other)}`);
    }
    if (!NULLABLE_MEMBERS.includes(member)) {
      assert.deepEqual(await faultOfText(fileOf({ ...MARKED_REPORTED, [member]: null })), { kind: 'member-kind', member }, `${member} as null`);
    }
  }
});

test('a number that is not written in digits only, or that no number holds exactly, is refused by its kind', async () => {
  const written = (member: SettingsMember, number: string): string =>
    fileOf({ ...MARKED_DECLARED, [member]: MARK }).replace(`"${member}":"${MARK}"`, `"${member}":${number}`);
  for (const member of ['dimensions', 'deadlineMs', 'maxBatch', 'maxInputBytes', 'maxRequestBytes', 'maxResponseBytes'] as const) {
    for (const number of ['4.0', '4e0', '-4', '4.5', '9007199254740993']) {
      assert.deepEqual(await faultOfText(written(member, number)), { kind: 'member-kind', member }, `${member} as ${number}`);
    }
  }
});

test('members that state a configuration the client refuses are refused with the client\'s reason', async () => {
  const refused: readonly (readonly [EmbeddingConfiguration, SearchSettingsFault])[] = [
    [{ ...MARKED_DECLARED, manifestUrl: MARKED_REPORTED.manifestUrl }, { kind: 'configuration-refused', failure: { kind: 'configuration', fault: 'identity-both' } }],
    [{ ...MARKED_REPORTED, manifestUrl: null }, { kind: 'configuration-refused', failure: { kind: 'configuration', fault: 'identity-neither' } }],
    [{ ...MARKED_DECLARED, model: null }, { kind: 'configuration-refused', failure: { kind: 'configuration', fault: 'identity-neither' } }],
    [{ ...MARKED_REPORTED, operationUrl: `/${MARK}/v1/embeddings` }, { kind: 'configuration-refused', failure: { kind: 'configuration', fault: 'operation-url' } }],
    [{ ...MARKED_REPORTED, manifestUrl: `${MARK}` }, { kind: 'configuration-refused', failure: { kind: 'configuration', fault: 'manifest-url' } }],
    [{ ...MARKED_REPORTED, manifestUrl: `http://other.test:8000/${MARK}` }, { kind: 'configuration-refused', failure: { kind: 'configuration', fault: 'manifest-url-origin' } }],
    [{ ...MARKED_REPORTED, credentialFile: '' }, { kind: 'configuration-refused', failure: { kind: 'configuration', fault: 'credential-file' } }],
    [{ ...MARKED_REPORTED, maxBatch: 0 }, { kind: 'configuration-refused', failure: { kind: 'configuration', fault: 'bounds' } }],
    [{ ...MARKED_DECLARED, normalization: `l2-${MARK}` }, { kind: 'configuration-refused', failure: { kind: 'configuration', fault: 'space' } }],
    [{ ...MARKED_DECLARED, queryPrefix: `${MARK}\u0085` }, { kind: 'configuration-refused', failure: { kind: 'manifest', fault: 'control-character' } }],
  ];
  for (const [configuration, fault] of refused) {
    assert.throws(() => embeddingService(configuration, nodeEmbeddingDependencies()));
    assert.deepEqual(await faultOfText(fileOf(configuration)), fault, inspect(fault));
  }
});

test('the reader of Node reads the file where Home Manager links it, and does not open the credential file', async () => {
  await withDirectory(async (directory) => {
    const agent = join(directory, 'agent');
    const store = join(directory, 'store');
    mkdirSync(agent);
    mkdirSync(store);
    const dependencies = nodeSearchSettingsDependencies();
    assert.deepEqual(await readSearchSettings(agent, dependencies), { embedding: null });
    assert.deepEqual(await readSearchSettings(join(directory, 'no-agent-directory'), dependencies), { embedding: null });
    // The credential file of this configuration does not exist: a reader that opened it would fail.
    const configuration = reportedConfiguration({ credentialFile: join(directory, 'no-credential-file') });
    writeFileSync(join(store, 'settings'), fileOf(configuration));
    symlinkSync(join(store, 'settings'), join(agent, SEARCH_SETTINGS_FILE));
    assert.deepEqual(await readSearchSettings(agent, dependencies), { embedding: configuration });
  });
});

test('the reader of Node refuses what is at the path and is no readable file of the bound', async () => {
  await withDirectory(async (directory) => {
    const dependencies = nodeSearchSettingsDependencies();
    const dangling = join(directory, 'dangling');
    mkdirSync(dangling);
    symlinkSync(join(directory, `gone-${MARK}`), join(dangling, SEARCH_SETTINGS_FILE));
    assert.deepEqual(await faultOf(readSearchSettings(dangling, dependencies)), { kind: 'unreadable' });
    const asDirectory = join(directory, 'as-directory');
    mkdirSync(join(asDirectory, SEARCH_SETTINGS_FILE), { recursive: true });
    assert.deepEqual(await faultOf(readSearchSettings(asDirectory, dependencies)), { kind: 'unreadable' });
    const underFile = join(directory, 'a-file');
    writeFileSync(underFile, MARK);
    assert.deepEqual(await faultOf(readSearchSettings(underFile, dependencies)), { kind: 'unreadable' });
    // A pipe that nothing writes to: a reader that waited for a writer would never answer.
    const pipe = join(directory, 'pipe');
    mkdirSync(pipe);
    execFileSync('mkfifo', [join(pipe, SEARCH_SETTINGS_FILE)]);
    assert.deepEqual(await faultOf(readSearchSettings(pipe, dependencies)), { kind: 'unreadable' });
    const linkedPipe = join(directory, 'linked-pipe');
    mkdirSync(linkedPipe);
    symlinkSync(join(pipe, SEARCH_SETTINGS_FILE), join(linkedPipe, SEARCH_SETTINGS_FILE));
    assert.deepEqual(await faultOf(readSearchSettings(linkedPipe, dependencies)), { kind: 'unreadable' });
    const large = join(directory, 'large');
    mkdirSync(large);
    writeFileSync(join(large, SEARCH_SETTINGS_FILE), fileOf(MARKED_REPORTED) + ' '.repeat(MAX_SEARCH_SETTINGS_BYTES));
    assert.deepEqual(await faultOf(readSearchSettings(large, dependencies)), { kind: 'too-large', maxBytes: MAX_SEARCH_SETTINGS_BYTES });
  });
});

// The files that the evaluation of `programs.pi.search.embedding` produced (the flake check `pi-search-hm-eval`): one
// directory for each configuration that the module accepts, among them one of each kind of identity and those that
// stand on the module's bounds, each with the settings file as Home Manager writes it and beside it the members as
// the evaluation set them. The flake check of this package names their directory.
const HOME_MANAGER_FILES = 'PI_SEARCH_SETTINGS_FILES';
const MEMBERS_AS_SET = 'members.json';

test('every file Home Manager writes is read as the members that were set, which the client accepts', async () => {
  const files = process.env[HOME_MANAGER_FILES];
  assert.ok(files !== undefined, `${HOME_MANAGER_FILES} names no directory: the flake check ponygirls-pi-search gives it the files of pi-search-hm-eval`);
  const configurations = readdirSync(files);
  for (const required of ['reported', 'declared', 'reported-largest', 'declared-largest']) {
    assert.ok(configurations.includes(required), `no configuration ${required}`);
  }
  for (const name of configurations) {
    const directory = join(files, name);
    const set: unknown = JSON.parse(readFileSync(join(directory, MEMBERS_AS_SET), 'utf8'));
    const { embedding } = await readSearchSettings(directory, nodeSearchSettingsDependencies());
    assert.ok(embedding !== null, name);
    assert.deepEqual(embedding, set, name);
    const service = embeddingService(embedding, nodeEmbeddingDependencies());
    if (embedding.manifestUrl === null) {
      // A declared identity is answered from the configuration: no request is made.
      const { space } = await service.current(NEVER_ABORTED);
      const { model, revision, dimensions, sendDimensions, queryPrefix, documentPrefix, normalization } = embedding;
      assert.deepEqual(space, { model, revision, dimensions, sendDimensions, queryPrefix, documentPrefix, normalization }, name);
    }
  }
});

test('the largest file Home Manager writes has exactly the most bytes that are read', () => {
  const files = process.env[HOME_MANAGER_FILES];
  assert.ok(files !== undefined, `${HOME_MANAGER_FILES} names no directory`);
  assert.equal(readFileSync(join(files, 'reported-largest', SEARCH_SETTINGS_FILE)).length, MAX_SEARCH_SETTINGS_BYTES);
});

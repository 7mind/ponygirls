/**
 * How the scripts here reach Pi's SDK, the engine and the extension under test: each by the path of its built
 * package, given as an argument. The extension's sources import the SDK and the engine by name; inside a Pi session
 * Pi's own loader resolves those names, and for the modules that the preparation imports directly this file does.
 */
import { readFileSync } from 'node:fs';
import { registerHooks } from 'node:module';
import { join } from 'node:path';
import { pathToFileURL } from 'node:url';

/** The directory of the context archive extension inside the bundle of extensions. */
export const ARCHIVE_EXTENSION = 'ponygirls-context-archive';

/** The entry module of a package, as its package.json exports it. */
function entryOf(root) {
  const main = JSON.parse(readFileSync(join(root, 'package.json'), 'utf8')).exports['.'];
  const relative = main.import === undefined ? main.default : main.import;
  return pathToFileURL(join(root, relative)).href;
}

/** Pi's SDK from the package of Pi (`.#pi-coding-agent`). */
export async function loadSdk(piPackage) {
  return import(entryOf(sdkRoot(piPackage)));
}
export const sdkRoot = (piPackage) => join(piPackage, 'lib/node_modules/pi-monorepo');

/**
 * The modules of the extension that the preparation drives itself: the planner and the recall of `src/archive.ts`,
 * the text index of `src/search.ts`, the hybrid object of `src/hybrid.ts`. They are the files of the bundle, not of
 * the working tree.
 */
export async function loadArchiveModules(piPackage, extensions) {
  const sdk = entryOf(sdkRoot(piPackage));
  registerHooks({ resolve: (specifier, context, nextResolve) => nextResolve(specifier === '@earendil-works/pi-coding-agent' ? sdk : specifier, context) });
  const from = (file) => import(pathToFileURL(join(extensions, ARCHIVE_EXTENSION, file)).href);
  return { archive: await from('src/archive.ts'), search: await from('src/search.ts'), hybrid: await from('src/hybrid.ts') };
}

/** The name of the file in a Pi agent directory that switches the hybrid mode on, and what it holds. */
export const HYBRID_SWITCH_FILE = 'context-archive-hybrid.json';
export const HYBRID_SWITCH = '{"version":1,"enabled":true}';
/** The file in a Pi agent directory that names the embedding service, as the Home Manager option writes it. */
export const SEARCH_SETTINGS_FILE = 'search-defaults.json';

/**
 * The search settings of a subject's agent directory: the service of the three arguments, which reports its
 * manifest, with the bounds this host's deployed settings have. The credential's file is named; nothing opens it
 * here.
 */
export function searchSettings({ operationUrl, manifestUrl, credentialFile }) {
  return JSON.stringify({ version: 1, embedding: {
    operationUrl, credentialFile, manifestUrl,
    model: null, revision: null, dimensions: null, sendDimensions: null, queryPrefix: null, documentPrefix: null, normalization: null,
    deadlineMs: 30_000, maxBatch: 16, maxInputBytes: 16_384, maxRequestBytes: 1_048_576, maxResponseBytes: 1_048_576,
  } });
}

/** What the status text of the extension says about its two indexes; null where a line is not there. */
export function indexStatus(statusText) {
  const text = /\nSearch index: (\d+) archives indexed by this session/u.exec(statusText);
  const hybrid = /\nHybrid search: on; (\d+) of (\d+) passages embedded, (\d+) of them ready to rank([^\n]*)/u.exec(statusText);
  return {
    indexed: text === null ? null : Number(text[1]),
    hybrid: hybrid === null ? null : { embedded: Number(hybrid[1]), passages: Number(hybrid[2]), ready: Number(hybrid[3]), remark: hybrid[4] },
    hybridLine: (/\nHybrid search: [^\n]*/u.exec(statusText) ?? [null])[0],
    indexLine: (/\nSearch index: [^\n]*/u.exec(statusText) ?? [null])[0],
  };
}

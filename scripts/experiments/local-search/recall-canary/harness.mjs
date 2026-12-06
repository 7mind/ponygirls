/**
 * How the scripts of the canary reach Pi's SDK and the extensions under test: by the paths of their built packages,
 * given as arguments. The modules that the preparation drives itself are the files of the bundle, not of the tree.
 */
import { createHash } from 'node:crypto';
import { readFileSync } from 'node:fs';
import { registerHooks } from 'node:module';
import { join } from 'node:path';
import { pathToFileURL } from 'node:url';
import { sdkRoot } from '../model-comparison/harness.mjs';

export { loadSdk } from '../model-comparison/harness.mjs';

/** The extensions of a subject session, as directories of the bundle: the two sources, and the tool under test. */
export const HISTORIAN_EXTENSION = 'ponygirls-historian';
export const ARCHIVE_EXTENSION = 'ponygirls-context-archive';
export const RECALL_EXTENSION = 'ponygirls-recall';
export const extensionEntry = (extensions, name) => join(extensions, name, 'index.ts');

/** The entry module of a package, as its package.json exports it. */
function entryOf(root) {
  const main = JSON.parse(readFileSync(join(root, 'package.json'), 'utf8')).exports['.'];
  const relative = main.import === undefined ? main.default : main.import;
  return pathToFileURL(join(root, relative)).href;
}

/**
 * The modules of the bundle that the preparation calls: the archive's planner, and the Historian's store with what
 * names a project and a piece of evidence. The extensions' sources import Pi's SDK by name; here that name is the
 * SDK of the package given.
 */
export async function loadFixtureModules(piPackage, extensions) {
  const sdk = entryOf(sdkRoot(piPackage));
  registerHooks({ resolve: (specifier, context, nextResolve) => nextResolve(specifier === '@earendil-works/pi-coding-agent' ? sdk : specifier, context) });
  const from = (file) => import(pathToFileURL(join(extensions, file)).href);
  return {
    archive: await from(`${ARCHIVE_EXTENSION}/src/archive.ts`),
    store: await from(`${HISTORIAN_EXTENSION}/src/store.ts`),
    evidence: await from(`${HISTORIAN_EXTENSION}/src/evidence.ts`),
    model: await from(`${HISTORIAN_EXTENSION}/src/model.ts`),
    project: await from('ponygirls-inbox/src/project.ts'),
  };
}

export const sha256 = (data) => createHash('sha256').update(data).digest('hex');

/** How many archives the status text of the context archive says this session's instance has indexed; null where it does not say. */
export function indexedArchives(statusText) {
  const found = /\nSearch index: (\d+) archives indexed by this session/u.exec(`\n${statusText}`);
  return found === null ? null : Number(found[1]);
}

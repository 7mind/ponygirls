/**
 * How the scripts of this directory reach the engine and the embedding service: the built package
 * `ponygirls-pi-search` by its path, and the service by the three values that the runner takes as arguments. The
 * credential's file is named to the engine's client, which reads it at each request; nothing here opens it.
 */
import { readFileSync } from 'node:fs';
import { join } from 'node:path';
import { pathToFileURL } from 'node:url';

/** The bounds of the client's configuration; the values of the package's own live check, with a longer deadline
 *  because the host's GPU is shared. */
const DEADLINE_MS = 120_000;
const MAX_BATCH = 16;
const MAX_INPUT_BYTES = 8192;
const MAX_REQUEST_BYTES = 262_144;
const MAX_RESPONSE_BYTES = 4_194_304;

/** The module of the built package, as its package.json exports it. */
export async function loadEngine(packageRoot) {
  const main = JSON.parse(readFileSync(join(packageRoot, 'package.json'), 'utf8')).exports['.'];
  const relative = main.import === undefined ? main.default : main.import;
  return import(pathToFileURL(join(packageRoot, relative)).href);
}

/** The engine's client of a service that reports its manifest. */
export function serviceOf(engine, { operationUrl, manifestUrl, credentialFile }) {
  const configuration = {
    operationUrl, credentialFile, manifestUrl,
    model: null, revision: null, dimensions: null, sendDimensions: null, queryPrefix: null, documentPrefix: null, normalization: null,
    deadlineMs: DEADLINE_MS, maxBatch: MAX_BATCH, maxInputBytes: MAX_INPUT_BYTES, maxRequestBytes: MAX_REQUEST_BYTES, maxResponseBytes: MAX_RESPONSE_BYTES,
  };
  return engine.embeddingService(configuration, engine.nodeEmbeddingDependencies());
}

/** What a failure was, without anything a service or a file system put into it. */
export function failureText(error) {
  if (error !== null && typeof error === 'object' && 'reason' in error) return JSON.stringify(error.reason);
  return error instanceof Error ? `${error.name}: ${error.message}` : 'an unknown error';
}

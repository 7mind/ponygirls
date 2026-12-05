import { EmbeddingError, type ConfigurationFault } from './errors.ts';
import { validateManifest, type EmbeddingManifest } from './manifest.ts';
import { spaceUsable, type EmbeddingSpace } from './space.ts';

/** How an embedding service is reached and how its identity is stated: the members of the block of
 *  `nix/lib/embedding-options.nix`, one for one. The identity is stated in exactly one of two ways. Reported:
 *  `manifestUrl` alone, with the seven members of the space null. Declared: all seven, with `manifestUrl` null. */
export interface EmbeddingConfiguration {
  /** The full URL of the embedding operation. */
  readonly operationUrl: string;
  /** A file that holds the credential; an empty one means that no `Authorization` is sent. */
  readonly credentialFile: string;
  readonly manifestUrl: string | null;
  readonly model: string | null;
  readonly revision: string | null;
  readonly dimensions: number | null;
  readonly sendDimensions: boolean | null;
  readonly queryPrefix: string | null;
  readonly documentPrefix: string | null;
  readonly normalization: string | null;
  /** The deadline of one request to the embedding operation. */
  readonly deadlineMs: number;
  /** The most texts of one request. */
  readonly maxBatch: number;
  /** The most UTF-8 bytes of one text with its prefix. */
  readonly maxInputBytes: number;
  /** The most UTF-8 bytes of one request's body. */
  readonly maxRequestBytes: number;
  /** The most bytes read of one answer's body. */
  readonly maxResponseBytes: number;
}

export const MAX_DEADLINE_MS = 86_400_000;
export const MAX_BATCH = 1024;

/** How the operation is reached, and the bounds of one request. */
export interface EmbeddingTransport {
  readonly operationUrl: string;
  readonly credentialFile: string;
  readonly deadlineMs: number;
  readonly maxBatch: number;
  readonly maxInputBytes: number;
  readonly maxRequestBytes: number;
  readonly maxResponseBytes: number;
}

export type CheckedIdentity =
  | { readonly kind: 'reported'; readonly manifestUrl: string }
  | { readonly kind: 'declared'; readonly manifest: EmbeddingManifest };

export interface CheckedConfiguration {
  readonly transport: EmbeddingTransport;
  readonly identity: CheckedIdentity;
}

const HTTP_PROTOCOLS: readonly string[] = ['http:', 'https:'];
const FRAGMENT_MARK = '#';
// Node's URL parser reads `http:host` and `http:///host` as `http://host/`. A full URL names its host as written.
const SCHEME_AND_HOST_AS_WRITTEN = /^https?:\/\/[^/?#\\\s]/i;

function refuse(fault: ConfigurationFault): never {
  throw new EmbeddingError({ kind: 'configuration', fault });
}

/** A full HTTP URL: scheme http or https, a host, no user information and no fragment. */
function httpUrl(text: string, fault: ConfigurationFault): URL {
  if (!SCHEME_AND_HOST_AS_WRITTEN.test(text) || !URL.canParse(text)) return refuse(fault);
  const url = new URL(text);
  const full = HTTP_PROTOCOLS.includes(url.protocol) && url.hostname.length > 0
    && url.username.length === 0 && url.password.length === 0 && !text.includes(FRAGMENT_MARK);
  return full ? url : refuse(fault);
}

function positiveWhole(value: number): boolean {
  return Number.isSafeInteger(value) && value >= 1;
}

function declaredSpace(configuration: EmbeddingConfiguration): EmbeddingSpace | null {
  const { model, revision, dimensions, sendDimensions, queryPrefix, documentPrefix, normalization } = configuration;
  if (model === null || revision === null || dimensions === null || sendDimensions === null
    || queryPrefix === null || documentPrefix === null || normalization === null) return null;
  return { model, revision, dimensions, sendDimensions, queryPrefix, documentPrefix, normalization };
}

function statesNoSpaceMember(configuration: EmbeddingConfiguration): boolean {
  const { model, revision, dimensions, sendDimensions, queryPrefix, documentPrefix, normalization } = configuration;
  return model === null && revision === null && dimensions === null && sendDimensions === null
    && queryPrefix === null && documentPrefix === null && normalization === null;
}

/** The checked form of a configuration, else throws: the `configuration` failure, or the `manifest` failure for a
 *  declared space that is usable but outside a manifest's bounds. */
export function checkedConfiguration(configuration: EmbeddingConfiguration): CheckedConfiguration {
  const { operationUrl, credentialFile, manifestUrl, deadlineMs, maxBatch, maxInputBytes, maxRequestBytes, maxResponseBytes } = configuration;
  const operation = httpUrl(operationUrl, 'operation-url');
  if (credentialFile.length === 0) return refuse('credential-file');
  const bounded = positiveWhole(deadlineMs) && deadlineMs <= MAX_DEADLINE_MS && positiveWhole(maxBatch) && maxBatch <= MAX_BATCH
    && positiveWhole(maxInputBytes) && positiveWhole(maxRequestBytes) && positiveWhole(maxResponseBytes);
  if (!bounded) return refuse('bounds');
  const transport: EmbeddingTransport = { operationUrl, credentialFile, deadlineMs, maxBatch, maxInputBytes, maxRequestBytes, maxResponseBytes };
  const space = declaredSpace(configuration);
  if (manifestUrl !== null) {
    if (!statesNoSpaceMember(configuration)) return refuse('identity-both');
    // The credential of the operation is sent to the manifest's address, so it must be of the same origin.
    if (httpUrl(manifestUrl, 'manifest-url').origin !== operation.origin) return refuse('manifest-url-origin');
    return { transport, identity: { kind: 'reported', manifestUrl } };
  }
  if (space === null) return refuse('identity-neither');
  if (!spaceUsable(space)) return refuse('space');
  const manifest: EmbeddingManifest = { space, details: null };
  validateManifest(manifest);
  return { transport, identity: { kind: 'declared', manifest } };
}

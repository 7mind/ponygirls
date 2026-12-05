export { embeddingService, MANIFEST_DEADLINE_MS, type BoundEmbedder, type EmbeddingService } from './service.ts';
export { MAX_BATCH, MAX_DEADLINE_MS, type EmbeddingConfiguration } from './configuration.ts';
export type { CredentialFileReader, DeadlineTimer, EmbeddingDependencies, HttpAnswer, HttpAnswerHeaders, HttpFetch, HttpRequest } from './dependencies.ts';
export { nodeEmbeddingDependencies } from './node.ts';
export { EmbeddingError, type ConfigurationFault, type EmbeddingFailure, type InputFault, type ManifestFault, type OutputFault } from './errors.ts';
export { SPACE_HEADER } from './exchange.ts';
export { MAX_CREDENTIAL_BYTES } from './credential.ts';
export {
  manifestDocument, manifestId, parseManifest, validateManifest, MANIFEST_FORMAT, MAX_MANIFEST_BYTES, MAX_MANIFEST_NAME_UNITS,
  MAX_MANIFEST_PREFIX_UNITS, MAX_MATRYOSHKA_WIDTHS, MAX_NATIVE_DIMENSIONS, type EmbeddingManifest, type ManifestDetails,
} from './manifest.ts';
export { spaceDescriptor, spaceId, MAX_DIMENSIONS, NORMALIZATION_COSINE, SPACE_FORMAT, type EmbeddingSpace } from './space.ts';

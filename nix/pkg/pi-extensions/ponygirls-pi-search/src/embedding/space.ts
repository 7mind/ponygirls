import { createHash } from 'node:crypto';

/** The space every vector of one model configuration lies in. Vectors of spaces of one id are comparable; vectors of
 *  spaces of different ids never are. */
export interface EmbeddingSpace {
  readonly model: string;
  readonly revision: string;
  readonly dimensions: number;
  /** Whether a request names the dimensions. */
  readonly sendDimensions: boolean;
  readonly queryPrefix: string;
  readonly documentPrefix: string;
  readonly normalization: string;
}

export const SPACE_FORMAT = 'embedding-space-v2';
export const MAX_DIMENSIONS = 4000;
export const NORMALIZATION_COSINE = 'cosine';

const UNPAIRED_SURROGATE = /\p{Surrogate}/gu;
// The reference hashes the UTF-8 bytes its JVM makes of the descriptor, and those have a question mark for an
// unpaired surrogate. A space with one is refused wherever a manifest is validated; its id is still the reference's.
const UNPAIRED_SURROGATE_AS_HASHED = '?';

function hashed(text: string): string {
  return text.replace(UNPAIRED_SURROGATE, UNPAIRED_SURROGATE_AS_HASHED);
}

/** The descriptor an id is the hash of: a compact JSON array with only the escapes JSON requires. */
export function spaceDescriptor(space: EmbeddingSpace): string {
  return JSON.stringify([
    SPACE_FORMAT, hashed(space.model), hashed(space.revision), space.dimensions, space.sendDimensions,
    hashed(space.queryPrefix), hashed(space.documentPrefix), hashed(space.normalization),
  ]);
}

/** The id of a space: the SHA-256 of its descriptor's UTF-8 bytes, in lowercase hexadecimal digits. */
export function spaceId(space: EmbeddingSpace): string {
  return createHash('sha256').update(spaceDescriptor(space), 'utf8').digest('hex');
}

/** Whether the space is one a service can embed under: a model and a revision, 1 to 4000 whole dimensions, cosine. */
export function spaceUsable(space: EmbeddingSpace): boolean {
  return space.model.length > 0 && space.revision.length > 0
    && Number.isInteger(space.dimensions) && space.dimensions >= 1 && space.dimensions <= MAX_DIMENSIONS
    && space.normalization === NORMALIZATION_COSINE;
}

import type { EmbeddingFailure } from '../embedding/errors.ts';

/** The members of the settings file: the two of the file, then those of its `embedding`. */
export type SettingsMember =
  | 'version' | 'embedding'
  | 'operationUrl' | 'credentialFile' | 'manifestUrl'
  | 'model' | 'revision' | 'dimensions' | 'sendDimensions' | 'queryPrefix' | 'documentPrefix' | 'normalization'
  | 'deadlineMs' | 'maxBatch' | 'maxInputBytes' | 'maxRequestBytes' | 'maxResponseBytes';

/** Which object of the settings file a fault is of. */
export type SettingsObject = 'file' | 'embedding';

/** Why the settings file is refused. A caller tells the reasons apart by `kind`. No value here holds a text, a
 *  number or a member's name that the file wrote: `member` is a name of the reader's own. */
export type SearchSettingsFault =
  /** Something is at the file's path and it could not be read. */
  | { readonly kind: 'unreadable' }
  | { readonly kind: 'too-large'; readonly maxBytes: number }
  /** The file's bytes are no JSON document in UTF-8. */
  | { readonly kind: 'not-json' }
  /** The document, or its `embedding`, is no JSON object. */
  | { readonly kind: 'not-an-object'; readonly object: SettingsObject }
  | { readonly kind: 'missing-member'; readonly member: SettingsMember }
  /** An object holds a member that the reader does not know. */
  | { readonly kind: 'unknown-member'; readonly object: SettingsObject }
  /** `version` is a whole number written in digits, of any size, and not the reader's. */
  | { readonly kind: 'another-version'; readonly supported: number }
  /** A member's value is not of the member's kind: a text, a truth value or a whole number written in digits. */
  | { readonly kind: 'member-kind'; readonly member: SettingsMember }
  /** The members are read and state a configuration that the embedding client refuses. */
  | { readonly kind: 'configuration-refused'; readonly failure: EmbeddingFailure };

export class SearchSettingsError extends Error {
  readonly reason: SearchSettingsFault;
  constructor(reason: SearchSettingsFault) {
    super(`the search settings are refused: ${describe(reason)}`);
    this.name = 'SearchSettingsError';
    this.reason = reason;
  }
}

function describe(reason: SearchSettingsFault): string {
  switch (reason.kind) {
    case 'unreadable': return 'the file could not be read';
    case 'too-large': return `the file is larger than its bound of ${reason.maxBytes} bytes`;
    case 'not-json': return 'the file is no JSON in UTF-8';
    case 'not-an-object': return reason.object === 'file' ? 'the file is no JSON object' : 'the member embedding is no JSON object';
    case 'missing-member': return `the member ${reason.member} is missing`;
    case 'unknown-member': return reason.object === 'file' ? 'the file holds a member that is not known' : 'the member embedding holds a member that is not known';
    case 'another-version': return `the file is of another version than ${reason.supported}`;
    case 'member-kind': return `the member ${reason.member} is not of its kind`;
    case 'configuration-refused': return reason.failure.kind === 'configuration' || reason.failure.kind === 'manifest'
      ? `the embedding client refuses the configuration (${reason.failure.kind}: ${reason.failure.fault})`
      : `the embedding client refuses the configuration (${reason.failure.kind})`;
  }
}

/** Why a manifest is refused. No value here holds a text of the manifest. */
export type ManifestFault =
  | 'too-large'
  | 'not-json'
  | 'not-an-object'
  | 'members'
  | 'not-a-text'
  | 'not-a-whole-number'
  | 'not-a-truth-value'
  | 'another-format'
  | 'details-not-an-object'
  | 'widths-not-a-list'
  | 'space'
  | 'name-too-long'
  | 'prefix-too-long'
  | 'control-character'
  | 'not-encodable'
  | 'detail-text'
  | 'weights'
  | 'input-tokens'
  | 'native-dimensions'
  | 'widths'
  | 'dimensions-not-served'
  | 'no-details'
  | 'not-the-declared';

export type ConfigurationFault =
  | 'operation-url'
  | 'manifest-url'
  | 'manifest-url-origin'
  | 'identity-both'
  | 'identity-neither'
  | 'space'
  | 'credential-file'
  | 'bounds';

/** Why the texts of a call are refused before anything is sent. */
export type InputFault = 'no-text' | 'not-encodable' | 'input-bound' | 'request-bound';

export type OutputFault = 'data' | 'count' | 'index' | 'indices' | 'vector';

/** Why a call of the embedding client failed. A caller tells the reasons apart by `kind`. No value here holds the
 *  credential, an address or a text of an answer. */
export type EmbeddingFailure =
  | { readonly kind: 'configuration'; readonly fault: ConfigurationFault }
  | { readonly kind: 'credential'; readonly fault: 'unavailable' | 'invalid' }
  | { readonly kind: 'manifest'; readonly fault: ManifestFault }
  | { readonly kind: 'input'; readonly fault: InputFault; readonly index: number | null }
  | { readonly kind: 'transport' }
  | { readonly kind: 'deadline'; readonly deadlineMs: number }
  | { readonly kind: 'cancelled' }
  | { readonly kind: 'status'; readonly status: number }
  | { readonly kind: 'response-bound'; readonly maxBytes: number }
  | { readonly kind: 'stamp'; readonly stamp: 'absent' | 'other' }
  | { readonly kind: 'not-json' }
  | { readonly kind: 'output'; readonly fault: OutputFault };

export class EmbeddingError extends Error {
  readonly reason: EmbeddingFailure;
  constructor(reason: EmbeddingFailure) {
    super(`embedding failed: ${describe(reason)}`);
    this.name = 'EmbeddingError';
    this.reason = reason;
  }
}

function describe(reason: EmbeddingFailure): string {
  switch (reason.kind) {
    case 'configuration': return `the configuration is invalid (${reason.fault})`;
    case 'credential': return `the credential file is ${reason.fault}`;
    case 'manifest': return `the manifest is refused (${reason.fault})`;
    case 'input': return reason.index === null ? `the texts are refused (${reason.fault})` : `the text at index ${reason.index} is refused (${reason.fault})`;
    case 'transport': return 'the request failed';
    case 'deadline': return `no answer within the deadline of ${reason.deadlineMs} ms`;
    case 'cancelled': return 'the call was cancelled';
    case 'status': return `the service answered with HTTP status ${reason.status}`;
    case 'response-bound': return `the answer is larger than its bound of ${reason.maxBytes} bytes`;
    case 'stamp': return reason.stamp === 'absent' ? 'the answer carries no stamp of an embedding space' : 'the answer does not carry the stamp of the bound manifest alone';
    case 'not-json': return 'the answer is no JSON';
    case 'output': return `the answer is no embedding output (${reason.fault})`;
  }
}

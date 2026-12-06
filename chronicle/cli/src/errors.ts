export type ErrorCode = 'usage' | 'invalid' | 'unauthorized' | 'forbidden' | 'not-found' | 'conflict' | 'gone' | 'indexed-view-retired' | 'indexed-view-disabled' | 'version-mismatch' | 'protocol-error' | 'too-large' | 'unavailable' | 'deadline' | 'uncertain' | 'credentials' | 'state';
export class CliError extends Error {
  constructor(readonly code: ErrorCode, message: string) { super(message); }
  get exitCode(): number {
    if (this.code === 'usage' || this.code === 'invalid') return 2;
    if (this.code === 'unauthorized' || this.code === 'forbidden' || this.code === 'credentials') return 3;
    if (this.code === 'not-found' || this.code === 'gone' || this.code === 'indexed-view-retired' || this.code === 'indexed-view-disabled') return 4;
    if (this.code === 'conflict') return 5;
    if (this.code === 'uncertain') return 7;
    return 6;
  }
}
/** `remoteMessage`: the server's message of a failure of `remoteFailure`, as the CLI shows a server text (`shownText`); null where the server sent none. */
export class RemoteError extends CliError { constructor(code: ErrorCode, message: string, readonly remoteCode: string | null = null, readonly remoteMessage: string | null) { super(code, message); } }
// Server codes for a failed query embedding on a semantic/hybrid search (ModelHttp/Models.scala), with CLI-owned texts for the fallback notice.
const EMBEDDING_FAILURES: Record<string, string> = { 'model-transport': 'embedding service unreachable', 'model-timeout': 'embedding service timed out', 'model-http': 'embedding service returned an HTTP error' };
// Server codes by which the server refuses a semantic/hybrid search for the state of its embedding model (CONTRACT.md); their messages are sentences of the
// server's own, which the fallback notice shows. The texts here stand in where the server sent no message. The codes are no members of `failures`.
const EMBEDDING_REFUSALS: Record<string, string> = {
  'embedding-held': 'the embedding service reports another model than the index was built with',
  'embedding-change': 'the archive is embedded again after a change of the embedding model',
};
/** Why a defaulted hybrid search falls back, for its notice; null for every failure that is no fallback. Decided by the server's code alone. */
export function embeddingFailure(error: unknown): string | null {
  if (!(error instanceof RemoteError) || error.remoteCode === null) return null;
  if (Object.hasOwn(EMBEDDING_FAILURES, error.remoteCode)) return `${EMBEDDING_FAILURES[error.remoteCode]} [${error.remoteCode}]`;
  if (Object.hasOwn(EMBEDDING_REFUSALS, error.remoteCode)) return `${error.remoteMessage ?? EMBEDDING_REFUSALS[error.remoteCode]} [${error.remoteCode}]`;
  return null;
}
const failures: Record<string, string> = {
  unauthorized: 'Authentication rejected; login again or check the selected bearer credential.',
  forbidden: 'The selected credential is not authorized for this operation.',
  'not-found': 'Resource not found or not accessible.',
  conflict: 'Selection, revision, or receipt conflicts; inspect current state before retrying.',
  gone: 'The source was purged.',
  'indexed-view-retired': 'The exact indexed generation was retired; choose another view explicitly.',
  'indexed-view-disabled': 'Indexing is off for this session; request the same revision without a generation to read the archived source.',
  'version-mismatch': 'Server does not support the sole current API 1.9.0.',
  'protocol-error': 'Server protocol response was rejected.',
  invalid: 'The server rejected the request parameters.',
  'too-large': 'Request or response exceeded the size bound.',
  unavailable: 'Service temporarily unavailable; no automatic mutation retry was attempted.',
};
const TERMINAL_UNSAFE = /[\u0000-\u0008\u000b-\u001f\u007f-\u009f\u00ad\u061c\u200b-\u200f\u2028-\u202e\u2060-\u206f\ufeff]/gu;
const HAS_TERMINAL_UNSAFE = new RegExp(TERMINAL_UNSAFE.source, 'u');
/** A long text is escaped slice by slice: one replacement over a text of many controls would hold a string per match at
  * once (4 GB for a 384 MiB answer of escaped U+007F). The class holds no surrogate, so a cut pair stays unchanged. */
const TERMINAL_SAFE_SLICE = 65536;
export function terminalSafe(text: string): string {
  const escape = (c: string): string => `\\u${c.charCodeAt(0).toString(16).padStart(4, '0')}`;
  if (text.length <= TERMINAL_SAFE_SLICE) return text.replace(TERMINAL_UNSAFE, escape);
  if (!HAS_TERMINAL_UNSAFE.test(text)) return text;
  const parts: string[] = []; for (let at = 0; at < text.length; at += TERMINAL_SAFE_SLICE) parts.push(text.slice(at, at + TERMINAL_SAFE_SLICE).replace(TERMINAL_UNSAFE, escape));
  return parts.join('');
}
/** A server's text as the CLI shows it: every secret of the request masked (as sent and as a JSON string body), as one
  * terminal-safe line; of a longer one its first characters, this many, and an ellipsis. So the failure's code and
  * message after the CLI's own text (`serverText`), and the message alone in a fallback notice
  * (`RemoteError.remoteMessage`). */
export const SERVER_TEXT_CHARACTERS = 512;
export interface ServerFailure { readonly message: unknown; readonly secrets: readonly string[] }
function masked(text: string, secrets: readonly string[]): string {
  const forms = secrets.filter(secret => secret !== '').flatMap(secret => [secret, JSON.stringify(secret).slice(1, -1)]);
  return [...new Set(forms)].sort((a, b) => b.length - a.length).reduce((result, form) => result.replaceAll(form, '[credential]'), text);
}
function shownText(text: string, secrets: readonly string[]): string {
  const head = Array.from(masked(text, secrets).slice(0, 2 * SERVER_TEXT_CHARACTERS + 2)).slice(0, SERVER_TEXT_CHARACTERS + 1).join('');
  const safe = Array.from(terminalSafe(head).replaceAll('\t', '\\u0009').replaceAll('\n', '\\u000a'));
  return safe.length > SERVER_TEXT_CHARACTERS ? `${safe.slice(0, SERVER_TEXT_CHARACTERS).join('')}…` : safe.join('');
}
/** The failure's message where the server sent one: a text that is not empty. A socket's failure always has a text; a tool error's is read as sent. */
function sentMessage(failure: ServerFailure | null): string | null { return failure === null || typeof failure.message !== 'string' || failure.message === '' ? null : failure.message; }
export function serverText(code: unknown, failure: ServerFailure | null): string {
  const message = sentMessage(failure); if (failure === null || message === null) return '';
  return ` Server ${shownText(`${typeof code === 'string' || typeof code === 'number' ? code : '(no code)'}: ${message}`, failure.secrets)}`;
}
export function remoteFailure(code: unknown, failure: ServerFailure | null = null): CliError {
  const remoteCode = typeof code === 'string' ? code : null; const shown = serverText(code, failure);
  const message = sentMessage(failure); const remoteMessage = failure === null || message === null ? null : shownText(message, failure.secrets);
  if (typeof code === 'string' && Object.hasOwn(failures, code)) return new RemoteError(code as ErrorCode, failures[code]! + shown, remoteCode, remoteMessage);
  // A refusal of a search for the state of the embedding model is the service unavailable for that search, under the server's own code.
  if (typeof code === 'string' && Object.hasOwn(EMBEDDING_REFUSALS, code)) return new RemoteError('unavailable', failures['unavailable']! + shown, remoteCode, remoteMessage);
  return new RemoteError('unavailable', 'The service returned an unrecognized error.' + shown, remoteCode, remoteMessage);
}
/** A recognized remote failure that settles a mutation's outcome (not applied, or applied and stored as this failure). */
export function definiteFailure(code: string): boolean { return Object.hasOwn(failures, code) && code !== 'unavailable'; }
/** A job operation of a token whose outcome is unknown: its request ID reads the stored outcome again (CONTRACT.md). */
export function jobUncertain(requestId: string): CliError {
  return new CliError('uncertain', `Outcome unknown: run the same command with --request-id ${requestId} to read the stored outcome; it is never applied twice.`);
}
export function uncertain(requestId: string | null): CliError {
  return new CliError('uncertain', requestId === null
    ? 'Mutation acknowledgement lost. Inspect account token/session state before another action; do not automatically retry.'
    : `Mutation acknowledgement lost. Recover with: chronicle receipt ${requestId}. Do not blindly retry; token secrets cannot be recovered.`);
}

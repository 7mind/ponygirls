import type { EmbeddingDependencies } from './dependencies.ts';
import { EmbeddingError } from './errors.ts';

export const MAX_CREDENTIAL_BYTES = 16384;

// What the reference strips from the end of the file's text: the JVM's white space, which is the Unicode space,
// line and paragraph separators without the three no-break spaces, and nine control characters.
const TRAILING_WHITE_SPACE = /[\t-\r\u001c-\u001f \u1680\u2000-\u2006\u2008-\u200a\u2028\u2029\u205f\u3000]+$/;
const CONTROL_CHARACTER = /[\u0000-\u001f\u007f]/;
// `fetch` takes a header's value as bytes, one for each character up to U+00FF.
const BEYOND_A_HEADER_BYTE = /[^\u0000-\u00ff]/;

/** The credential of a file: its text as strict UTF-8 without the white space at its end; empty for no credential.
 *  No failure here holds anything of the file or of why it could not be read. */
export async function readCredential(dependencies: EmbeddingDependencies, path: string): Promise<string> {
  let bytes: Uint8Array;
  let text: string;
  try {
    bytes = await dependencies.readCredentialFile(path, MAX_CREDENTIAL_BYTES);
    text = new TextDecoder('utf-8', { fatal: true, ignoreBOM: true }).decode(bytes);
  } catch {
    throw new EmbeddingError({ kind: 'credential', fault: 'unavailable' });
  }
  const credential = text.replace(TRAILING_WHITE_SPACE, '');
  if (CONTROL_CHARACTER.test(credential) || BEYOND_A_HEADER_BYTE.test(credential)) throw new EmbeddingError({ kind: 'credential', fault: 'invalid' });
  return credential;
}

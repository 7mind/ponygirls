import { closeSync, fstatSync, openSync } from 'node:fs';
import { join } from 'node:path';
import { openSearchIndex, type SearchIndex } from '@ponygirls/pi-search';
import { openCatalogue, type Catalogue, type SessionFile } from './catalogue.ts';
import { addressOf } from './keys.ts';
import { lineAt } from './lines.ts';
import { bodyOf, digestOf, readEntry, type Body, type PartKind } from './parts.ts';
import type { Redaction } from './redaction.ts';

/** The engine's two indices inside the root, by the body of text each holds. */
export const INDEX_DIRECTORIES: Readonly<Record<Body, string>> = { conversation: 'conversation', activity: 'activity' };

/** A part read back from its session file: the text that was indexed under the key. */
export interface PartRead { readonly kind: PartKind; readonly text: string; readonly file: SessionFile }

/** An index root that is open: its catalogue and its two indices. */
export interface SessionIndex {
  readonly catalogue: Catalogue;
  readonly conversation: SearchIndex;
  readonly activity: SearchIndex;
  /** The text of the part that `key` names, as it was indexed; null when it is not there: the file is gone or
   *  changed, the key names no document, or the part's text is no longer what the index holds under the key. */
  read(key: string): PartRead | null;
  close(): void;
}

function readPart(catalogue: Catalogue, indices: Readonly<Record<Body, SearchIndex>>, redaction: Redaction, key: string): PartRead | null {
  const address = addressOf(key);
  if (address === null) return null;
  const file = catalogue.file(address.file);
  if (file === null || address.offset >= file.offset) return null;
  let descriptor: number;
  try { descriptor = openSync(file.path, 'r'); } catch { return null; }
  try {
    const status = fstatSync(descriptor, { bigint: true });
    if (String(status.dev) !== file.device || String(status.ino) !== file.inode) return null;
    const line = lineAt(descriptor, address.offset, file.offset);
    if (line === null) return null;
    const part = readEntry(line, redaction).parts.find((candidate) => candidate.place === address.place);
    if (part === undefined) return null;
    // The digest is that of the text as it was indexed: a line that changed in place, or was redacted by other
    // rules, gives another text and is not handed out for this one.
    return indices[bodyOf(part.kind)].digestOf(key) === digestOf(part.text) ? { kind: part.kind, text: part.text, file } : null;
  } finally {
    closeSync(descriptor);
  }
}

/** Opens the index under `root`, and makes what is not there yet: the directory (mode 0700), the catalogue and
 *  the two indices. */
export function openSessionIndex(root: string, redaction: Redaction): SessionIndex {
  const catalogue = openCatalogue(root);
  const opened: SearchIndex[] = [];
  try {
    const conversation = openSearchIndex({ directory: join(root, INDEX_DIRECTORIES.conversation) });
    opened.push(conversation);
    const activity = openSearchIndex({ directory: join(root, INDEX_DIRECTORIES.activity) });
    opened.push(activity);
    const indices = { conversation, activity };
    return {
      catalogue, conversation, activity,
      read: (key) => readPart(catalogue, indices, redaction, key),
      close() { conversation.close(); activity.close(); catalogue.close(); },
    };
  } catch (error) {
    for (const index of opened) index.close();
    catalogue.close();
    throw error;
  }
}

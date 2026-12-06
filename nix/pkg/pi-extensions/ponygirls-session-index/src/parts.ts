import { createHash } from 'node:crypto';
import { guardedResult } from './guarded.ts';
import type { Redaction } from './redaction.ts';

/** The kinds of part, by the index that holds them. */
export const CONVERSATION_KINDS = ['user', 'assistant', 'summary'] as const;
export const ACTIVITY_KINDS = ['thinking', 'call', 'result'] as const;
export const PART_KINDS = [...CONVERSATION_KINDS, ...ACTIVITY_KINDS] as const;
export type PartKind = typeof PART_KINDS[number];
export type Body = 'conversation' | 'activity';

export function bodyOf(kind: PartKind): Body {
  return (CONVERSATION_KINDS as readonly PartKind[]).includes(kind) ? 'conversation' : 'activity';
}

/** One text of an entry as it is indexed: redacted. `place` is where the entry holds it: the position in the
 *  message's content, or 0 for a content that is one string and for a summary. */
export interface Part { readonly place: number; readonly kind: PartKind; readonly text: string }

/** What one line of a session file is to the index. */
export interface EntryRead {
  /** Whether the line is a JSON object of at most MAX_ENTRY_BYTES. */
  readonly entry: boolean;
  readonly parts: readonly Part[];
  /** Parts that the redaction could not read and that are therefore not indexed. */
  readonly unreadable: number;
  /** The entry is a tool result with text that its tool guards (`guarded.ts`): the tool's name, or `''` where
   *  the entry names none. Its text is no part. Null for every other entry. */
  readonly withheld: string | null;
  /** The session's name, where the entry sets it. */
  readonly name: string | null | undefined;
  readonly timestamp: string | undefined;
}

type Fields = Readonly<Record<string, unknown>>;
const NO_ENTRY: EntryRead = { entry: false, parts: [], unreadable: 0, withheld: null, name: undefined, timestamp: undefined };

function fields(value: unknown): Fields | null {
  return typeof value === 'object' && value !== null && !Array.isArray(value) ? value as Fields : null;
}

/** The kind of each block type of a message's content, by the message's role. A role or a block type that is
 *  not here gives no part: system messages, messages of extensions, direct shell commands, images. */
const BLOCK_KINDS: Readonly<Record<string, Readonly<Record<string, PartKind>>>> = {
  user: { text: 'user' },
  assistant: { text: 'assistant', thinking: 'thinking', toolCall: 'call' },
  toolResult: { text: 'result' },
};
const SUMMARY_ENTRIES: ReadonlySet<unknown> = new Set(['compaction', 'branch_summary']);
const RESULT_ROLE = 'toolResult';
const WHOLE_CONTENT_PLACE = 0;

export function digestOf(text: string): string {
  return createHash('sha256').update(text, 'utf8').digest('hex');
}

/** A longer line is not parsed: as a string and as a parsed value it would take several times its size of the
 *  worker's memory. No tool result or image that Pi writes comes near it. */
export const MAX_ENTRY_BYTES = 64 << 20;

/** The parts of one line, with their texts redacted. A text that is empty is no part. */
export function readEntry(line: Buffer, redaction: Redaction): EntryRead {
  if (line.length > MAX_ENTRY_BYTES) return NO_ENTRY;
  let parsed: unknown;
  try { parsed = JSON.parse(line.toString('utf8')); } catch { return NO_ENTRY; }
  const entry = fields(parsed);
  if (entry === null) return NO_ENTRY;
  const parts: Part[] = [];
  let unreadable = 0;
  let withheld: string | null = null;
  const add = (place: number, kind: PartKind, redacted: string | null): void => {
    if (redacted === null) unreadable += 1;
    else if (redacted !== '') parts.push({ place, kind, text: redacted });
  };
  if (entry.type === 'message') {
    const message = fields(entry.message);
    const kinds = message === null || typeof message.role !== 'string' ? undefined : BLOCK_KINDS[message.role];
    if (message !== null && message.role === RESULT_ROLE && guardedResult(message.toolName, message.details)) {
      // The text stays where the tool's extension can withhold it: it is neither redacted nor looked at further
      // than to know that there is some.
      const blocks: readonly unknown[] = typeof message.content === 'string' ? [{ type: 'text', text: message.content }] : Array.isArray(message.content) ? message.content : [];
      if (blocks.some((item) => { const block = fields(item); return block !== null && block.type === 'text' && typeof block.text === 'string' && block.text !== ''; })) {
        withheld = typeof message.toolName === 'string' ? message.toolName : '';
      }
    } else if (message !== null && kinds !== undefined) {
      if (typeof message.content === 'string') {
        if (kinds.text !== undefined && message.content !== '') add(WHOLE_CONTENT_PLACE, kinds.text, redaction.text(message.content));
      } else if (Array.isArray(message.content)) {
        for (const [place, item] of message.content.entries()) {
          const block = fields(item);
          const kind = block === null || typeof block.type !== 'string' ? undefined : kinds[block.type];
          if (block === null || kind === undefined) continue;
          if (kind === 'call') {
            // A call without arguments has no text in the file.
            if (block.arguments !== undefined) add(place, kind, redaction.json(block.arguments));
          } else {
            const text = kind === 'thinking' ? block.thinking : block.text;
            if (typeof text === 'string' && text !== '') add(place, kind, redaction.text(text));
          }
        }
      }
    }
  } else if (SUMMARY_ENTRIES.has(entry.type) && typeof entry.summary === 'string' && entry.summary !== '') {
    add(WHOLE_CONTENT_PLACE, 'summary', redaction.text(entry.summary));
  }
  const name = entry.type !== 'session_info' ? undefined : typeof entry.name === 'string' && entry.name !== '' ? entry.name : null;
  return { entry: true, parts, unreadable, withheld, name, timestamp: typeof entry.timestamp === 'string' ? entry.timestamp : undefined };
}

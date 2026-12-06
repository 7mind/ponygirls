import { readSync } from 'node:fs';

export const LINE_FEED = 0x0a;
const READ_BYTES = 1 << 20;
/** Most lines are short: one line is read in pieces that begin small and grow. */
const FIRST_READ_BYTES = 1 << 14;
const READ_GROWTH = 4;
/** A longer line is passed over without being held in memory: a file that holds one cannot stop the worker. */
export const MAX_LINE_BYTES = 64 << 20;

/** One line that ended with a line feed. `bytes` is the line without it, or null for a line above MAX_LINE_BYTES;
 *  `end` is the byte after its line feed. */
export interface Line { readonly offset: number; readonly end: number; readonly bytes: Buffer | null }

/** The lines of the bytes from `from` up to `to` that end with a line feed there, cut at the byte 0x0A and nowhere
 *  else. What follows the last line feed is not a line yet. */
export function* linesOf(descriptor: number, from: number, to: number): Generator<Line> {
  const buffer = Buffer.allocUnsafe(READ_BYTES);
  let pending: Buffer[] = [];
  let pendingBytes = 0;
  let lineStart = from;
  for (let position = from; position < to;) {
    const read = readSync(descriptor, buffer, 0, Math.min(buffer.length, to - position), position);
    if (read === 0) return;
    let consumed = 0;
    for (let at = buffer.subarray(0, read).indexOf(LINE_FEED); at >= 0; at = buffer.subarray(0, read).indexOf(LINE_FEED, consumed)) {
      const end = position + at + 1;
      const piece = buffer.subarray(consumed, at);
      const oversized = pendingBytes + piece.length > MAX_LINE_BYTES;
      // The buffer is used again for the next read, so a line is handed out as a copy.
      yield { offset: lineStart, end, bytes: oversized ? null : Buffer.concat([...pending, piece]) };
      pending = [];
      pendingBytes = 0;
      lineStart = end;
      consumed = at + 1;
    }
    if (consumed < read) {
      pendingBytes += read - consumed;
      if (pendingBytes <= MAX_LINE_BYTES) pending.push(Buffer.from(buffer.subarray(consumed, read)));
      else pending = [];
    }
    position += read;
  }
}

/** The line that begins at `offset` and ends with a line feed before `to`, without the line feed; null when there
 *  is none, or when it is above MAX_LINE_BYTES. */
export function lineAt(descriptor: number, offset: number, to: number): Buffer | null {
  const pieces: Buffer[] = [];
  let held = 0;
  for (let position = offset, size = FIRST_READ_BYTES; position < to; size = Math.min(size * READ_GROWTH, READ_BYTES)) {
    const buffer = Buffer.allocUnsafe(Math.min(size, to - position));
    const read = readSync(descriptor, buffer, 0, buffer.length, position);
    if (read === 0) return null;
    const end = buffer.subarray(0, read).indexOf(LINE_FEED);
    if (end >= 0) return Buffer.concat([...pieces, buffer.subarray(0, end)]);
    held += read;
    if (held > MAX_LINE_BYTES) return null;
    pieces.push(buffer.subarray(0, read));
    position += read;
  }
  return null;
}

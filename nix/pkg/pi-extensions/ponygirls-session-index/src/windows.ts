import { createHash } from 'node:crypto';
import { readSync } from 'node:fs';

/** How much of the beginning of what was read of a file, and of its end, is compared to notice that the file
 *  changed other than by an append. */
export const HEAD_WINDOW_BYTES = 4096;
export const TAIL_WINDOW_BYTES = 4096;

export interface WindowDigests { readonly headDigest: string; readonly tailDigest: string }

const digest = (bytes: Buffer): string => createHash('sha256').update(bytes).digest('hex');

function bytesAt(descriptor: number, from: number, to: number): Buffer {
  const buffer = Buffer.alloc(to - from);
  let held = 0;
  while (held < buffer.length) {
    const read = readSync(descriptor, buffer, held, buffer.length - held, from + held);
    if (read === 0) break;
    held += read;
  }
  return buffer.subarray(0, held);
}

/** The first and the last bytes of the part of a file that was read, taken from the bytes that were read. */
export class Windows {
  #head: Buffer;
  #tail: Buffer;

  constructor(head: Buffer, tail: Buffer) {
    this.#head = head;
    this.#tail = tail;
  }

  /** The windows of the first `offset` bytes of a file, as the file has them now. */
  static read(descriptor: number, offset: number): Windows {
    return new Windows(bytesAt(descriptor, 0, Math.min(HEAD_WINDOW_BYTES, offset)), bytesAt(descriptor, Math.max(0, offset - TAIL_WINDOW_BYTES), offset));
  }

  /** The bytes that follow what the windows cover were read. */
  extend(bytes: Buffer): void {
    if (this.#head.length < HEAD_WINDOW_BYTES) this.#head = Buffer.concat([this.#head, bytes.subarray(0, HEAD_WINDOW_BYTES - this.#head.length)]);
    this.#tail = bytes.length >= TAIL_WINDOW_BYTES
      ? Buffer.from(bytes.subarray(bytes.length - TAIL_WINDOW_BYTES))
      : Buffer.from(Buffer.concat([this.#tail, bytes]).subarray(-TAIL_WINDOW_BYTES));
  }

  digests(): WindowDigests {
    return { headDigest: digest(this.#head), tailDigest: digest(this.#tail) };
  }
}

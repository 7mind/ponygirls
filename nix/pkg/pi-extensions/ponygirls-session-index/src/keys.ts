/** Where a part is: the file's id in the catalogue, the byte at which the entry's line begins, and the part's
 *  place in the entry. A document's key is these three, and its group is the file. */
export interface PartAddress { readonly file: number; readonly offset: number; readonly place: number }

const SEPARATOR = ':';
const KEY = /^(0|[1-9][0-9]*):(0|[1-9][0-9]*):(0|[1-9][0-9]*)$/;

export function keyOf(address: PartAddress): string {
  return [address.file, address.offset, address.place].join(SEPARATOR);
}

export function groupOf(file: number): string {
  return String(file);
}

/** The address a key names, or null for a string that `keyOf` does not make. */
export function addressOf(key: string): PartAddress | null {
  const match = KEY.exec(key);
  if (match === null) return null;
  const [file, offset, place] = [Number(match[1]), Number(match[2]), Number(match[3])];
  return Number.isSafeInteger(file) && Number.isSafeInteger(offset) && Number.isSafeInteger(place) ? { file, offset, place } : null;
}

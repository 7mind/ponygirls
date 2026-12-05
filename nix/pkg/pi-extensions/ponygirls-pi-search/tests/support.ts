// What the tests share: a seeded generator of texts, and an index in each of the two places it can live.
import { mkdtempSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { openSearchIndex, type SearchIndex } from '../src/index.ts';

/** A deterministic stream of numbers (mulberry32). */
export class Random {
  private state: number;
  constructor(seed: number) { this.state = seed >>> 0; }
  /** A whole number from 0 up to, not including, `bound`. */
  below(bound: number): number {
    this.state = (this.state + 0x6d2b79f5) >>> 0;
    let mixed = this.state;
    mixed = Math.imul(mixed ^ (mixed >>> 15), mixed | 1);
    mixed ^= mixed + Math.imul(mixed ^ (mixed >>> 7), mixed | 61);
    return Math.floor((((mixed ^ (mixed >>> 14)) >>> 0) / 0x1_0000_0000) * bound);
  }
  pick<T>(items: readonly T[]): T {
    const item = items[this.below(items.length)];
    if (item === undefined) throw new Error('nothing to pick from');
    return item;
  }
}

const units = (...codes: number[]): string[] => codes.map((code) => String.fromCharCode(code));

/** The kinds of character a text is drawn from. Each is a list of strings of one code point or of one unpaired surrogate. */
export const ALPHABETS = {
  ascii: [...'abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789'],
  punctuation: [...'.,;:!?-_/()[]{}<>@#$%^&*+=|~`\''],
  jsonEscaped: ['"', '\\', '/', '\b', '\f', '\n', '\r', '\t'],
  whiteSpace: [' ', ' ', '\t', '\n', '\r', '\u000b', '\u0085', '\u00a0', '\u2003', '\u2028', '\u2029', '\u3000'],
  cjk: [...'中文検索東京日本語한국어かなカナ'],
  otherLetters: [...'ΑΣσςЖдéÉİıßǅ٣३'],
  combining: units(0x0301, 0x0308, 0x0307, 0x093f, 0x20dd, 0x200d),
  astral: ['😀', '🤣', '𐐀', '𐐨', '𠀀', '𝟎', '\u{10ffff}'],
  unpairedSurrogates: units(0xd800, 0xd83d, 0xdbff, 0xdc00, 0xde00, 0xdfff),
  controls: units(0x0000, 0x0001, 0x0008, 0x001b, 0x001f, 0x007f, 0x009f),
  special: units(0xfeff, 0xfffd, 0xfffe, 0xffff, 0xe000),
} as const;
export type AlphabetName = keyof typeof ALPHABETS;
export const ALL_ALPHABETS = Object.keys(ALPHABETS) as AlphabetName[];

/** A text of `length` characters, drawn from two or three of the given alphabets so that texts differ in kind. */
export function generatedText(random: Random, length: number, from: readonly AlphabetName[]): string {
  const chosen = [random.pick(from), random.pick(from), random.pick(from)];
  let text = '';
  for (let count = 0; count < length; count++) text += random.pick(ALPHABETS[random.pick(chosen)]);
  return text;
}

export interface Place { readonly name: string; open(): SearchIndex; dispose(): void }

/** The two places an index can live in; the contract is the same in both. */
export function places(): Place[] {
  const directories: string[] = [];
  return [
    { name: 'in memory', open: () => openSearchIndex({ directory: null }), dispose: () => undefined },
    {
      name: 'in a directory',
      open: () => {
        const directory = mkdtempSync(join(tmpdir(), 'pi-search-test-'));
        directories.push(directory);
        return openSearchIndex({ directory: join(directory, 'index') });
      },
      dispose: () => { for (const directory of directories.splice(0)) rmSync(directory, { recursive: true, force: true }); },
    },
  ];
}

/** Runs `body` on a fresh index of `place`, which is closed and removed afterwards. */
export function withIndex(place: Place, body: (index: SearchIndex) => void): void {
  const index = place.open();
  try { body(index); } finally { index.close(); place.dispose(); }
}

export const EVERYWHERE = { kind: 'all' } as const;

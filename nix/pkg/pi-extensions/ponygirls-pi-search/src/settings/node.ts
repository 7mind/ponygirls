import { constants } from 'node:fs';
import { lstat, open } from 'node:fs/promises';
import type { SearchSettingsDependencies } from './settings.ts';

const NOTHING_THERE = 'ENOENT';

function nothingThere(error: unknown): boolean {
  return error instanceof Error && 'code' in error && error.code === NOTHING_THERE;
}

/** The head of a file of Node's file system. Whether anything is at the path is asked of the path itself and not of
 *  what a link there points to: Home Manager writes the file as a link into the Nix store, and a link whose target
 *  is gone is a file that cannot be read, not an absent one. */
async function readHead(path: string, limit: number): Promise<Uint8Array | null> {
  try {
    await lstat(path);
  } catch (error) {
    if (nothingThere(error)) return null;
    throw error;
  }
  const handle = await open(path, constants.O_RDONLY);
  try {
    const bytes = new Uint8Array(limit);
    let length = 0;
    while (length < bytes.length) {
      const { bytesRead } = await handle.read(bytes, length, bytes.length - length, null);
      if (bytesRead === 0) break;
      length += bytesRead;
    }
    return bytes.subarray(0, length);
  } finally {
    await handle.close();
  }
}

/** The dependencies of a process of Node: its file system. */
export function nodeSearchSettingsDependencies(): SearchSettingsDependencies {
  return { readFileHead: readHead };
}

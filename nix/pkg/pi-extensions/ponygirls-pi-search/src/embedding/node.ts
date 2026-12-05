import { constants } from 'node:fs';
import { lstat, open, realpath } from 'node:fs/promises';
import { isAbsolute } from 'node:path';
import type { EmbeddingDependencies } from './dependencies.ts';

/** The reference's reader of a secret file: an absolute path, whose links are resolved at each read; the resolved
 *  leaf must be a regular file and is opened without following a link. */
async function readRegularFile(path: string, maxBytes: number): Promise<Uint8Array> {
  if (!isAbsolute(path)) throw new Error('the path of a credential file is not absolute');
  const resolved = await realpath(path);
  if (!(await lstat(resolved)).isFile()) throw new Error('a credential file is no regular file');
  const handle = await open(resolved, constants.O_RDONLY | constants.O_NOFOLLOW);
  try {
    const bytes = new Uint8Array(maxBytes + 1);
    let length = 0;
    while (length < bytes.length) {
      const { bytesRead } = await handle.read(bytes, length, bytes.length - length, null);
      if (bytesRead === 0) break;
      length += bytesRead;
    }
    if (length > maxBytes) throw new Error('a credential file is larger than its bound');
    return bytes.subarray(0, length);
  } finally {
    await handle.close();
  }
}

/** The dependencies of a process of Node: its `fetch`, its file system and its timers. */
export function nodeEmbeddingDependencies(): EmbeddingDependencies {
  return {
    fetch: (url, request) => fetch(url, { method: request.method, headers: request.headers.map(([name, value]) => [name, value]), body: request.body, signal: request.signal, redirect: request.redirect }),
    readCredentialFile: readRegularFile,
    timer: {
      schedule: (delayMs, action) => {
        const handle = setTimeout(action, delayMs);
        return () => clearTimeout(handle);
      },
    },
  };
}

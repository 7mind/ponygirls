import { Buffer } from 'node:buffer';
import { constants } from 'node:fs';
import { lstat, open, realpath } from 'node:fs/promises';
import { request as httpRequest } from 'node:http';
import { request as httpsRequest } from 'node:https';
import { isAbsolute } from 'node:path';
import { performance } from 'node:perf_hooks';
import type { EmbeddingDependencies, HttpAnswer, HttpRequest } from './dependencies.ts';

const HTTPS_PROTOCOL = 'https:';
const REPEATED_HEADER_SEPARATOR = ', ';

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

/** One exchange over Node's own HTTP client, on a connection of its own. Node's `fetch` is not used: it decodes a
 *  compressed body before the client can count the bytes received, and refuses the ports that a browser refuses. */
function exchangedOverHttp(url: string, request: HttpRequest): Promise<HttpAnswer> {
  return new Promise<HttpAnswer>((resolve, reject) => {
    const target = new URL(url);
    const send = target.protocol === HTTPS_PROTOCOL ? httpsRequest : httpRequest;
    const outgoing = send(target, { method: request.method, agent: false, signal: request.signal }, (response) => {
      const { statusCode, headersDistinct } = response;
      if (statusCode === undefined) {
        reject(new Error('an HTTP answer without a status'));
        return;
      }
      resolve({
        status: statusCode,
        headers: {
          get: (name) => {
            const values = headersDistinct[name.toLowerCase()];
            return values === undefined ? null : values.join(REPEATED_HEADER_SEPARATOR);
          },
        },
        body: response,
      });
    });
    outgoing.on('error', reject);
    for (const [name, value] of request.headers) outgoing.setHeader(name, value);
    if (request.body === null) {
      outgoing.end();
    } else {
      outgoing.setHeader('Content-Length', Buffer.byteLength(request.body, 'utf8'));
      outgoing.end(request.body, 'utf8');
    }
  });
}

/** The dependencies of a process of Node: its HTTP client, its file system, its monotonic clock and its timers. */
export function nodeEmbeddingDependencies(): EmbeddingDependencies {
  return {
    fetch: exchangedOverHttp,
    readCredentialFile: readRegularFile,
    timer: {
      now: () => performance.now(),
      schedule: (delayMs, action) => {
        const handle = setTimeout(action, delayMs);
        return () => clearTimeout(handle);
      },
    },
  };
}

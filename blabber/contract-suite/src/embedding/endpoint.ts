/**
 * The scripted embedding endpoint of the real-server world: the OpenAI-style operation the shared retrieval library
 * calls (`{"input": [...]}` answered by `{"data": [{"index", "embedding"}]}`), on the loopback, with the vectors of
 * `embedding/scripted.ts`. The process that runs the cases binds it to a port of the system's choice (port zero) and
 * keeps it bound; the throwaway server's configuration names the port it reports (`tests/run-real.sh`), so the cases
 * control it:
 *
 * - `seen(marker)` resolves once a document input containing `marker` has arrived. The server's one indexing worker
 *   claims its jobs one at a time in the order of their source ids, and publishes each before it claims the next: when
 *   the document of a message arrives, every message whose source id sorts before it and whose job was queued before
 *   that message was posted has been published.
 * - `hold(marker)` keeps every answer to a document input containing `marker` until the hold is released, so that a
 *   message stays unembedded for as long as a case needs; queries are never held. Its `arrived` is `seen(marker)`.
 *
 * It holds no secret and logs nothing; a malformed request is answered 400.
 */
import { createServer, type IncomingMessage, type Server, type ServerResponse } from "node:http";
import { DIMENSIONS, DOCUMENT_PREFIX, QUERY_PREFIX, SCRIPTED_MODEL, SCRIPTED_REVISION, scriptedVector } from "./scripted.ts";

export interface EmbeddingHold {
  arrived(): Promise<void>;
  release(): void;
}

export interface ScriptedEmbedding {
  /** The loopback port it is bound to. */
  readonly port: number;
  seen(marker: string): Promise<void>;
  hold(marker: string): EmbeddingHold;
  close(): Promise<void>;
}

interface Hold {
  marker: string;
  released: Promise<void>;
  release(): void;
}

interface Watch {
  marker: string;
  arrived(): void;
}

function documents(inputs: readonly string[]): string[] {
  return inputs.filter((input) => input.startsWith(DOCUMENT_PREFIX));
}

async function body(request: IncomingMessage): Promise<string> {
  const chunks: Buffer[] = [];
  for await (const chunk of request) chunks.push(chunk as Buffer);
  return Buffer.concat(chunks).toString("utf8");
}

function inputsOf(text: string): string[] | undefined {
  let parsed: unknown;
  try {
    parsed = JSON.parse(text);
  } catch {
    return undefined;
  }
  if (typeof parsed !== "object" || parsed === null || !("input" in parsed)) return undefined;
  const input = (parsed as { input: unknown }).input;
  return Array.isArray(input) && input.every((item) => typeof item === "string") ? input : undefined;
}

export async function startScriptedEmbedding(): Promise<ScriptedEmbedding> {
  /** Every document input that arrived. */
  const arrived: string[] = [];
  const holds: Hold[] = [];
  const watches: Watch[] = [];
  const answer = async (request: IncomingMessage, response: ServerResponse): Promise<void> => {
    const inputs = request.method === "POST" ? inputsOf(await body(request)) : undefined;
    if (inputs === undefined || inputs.length === 0) {
      response.writeHead(400, { "Content-Type": "application/json" }).end("{}");
      return;
    }
    const received = documents(inputs);
    arrived.push(...received);
    for (const watch of [...watches]) {
      if (received.some((input) => input.includes(watch.marker))) {
        watches.splice(watches.indexOf(watch), 1);
        watch.arrived();
      }
    }
    for (const hold of [...holds]) {
      if (received.some((input) => input.includes(hold.marker))) await hold.released;
    }
    const data = inputs.map((input, index) => ({ index, embedding: scriptedVector(input) }));
    response.writeHead(200, { "Content-Type": "application/json" }).end(JSON.stringify({ data }));
  };
  const server: Server = createServer((request, response) => {
    answer(request, response).catch(() => {
      if (!response.headersSent) response.writeHead(500).end();
      else response.destroy();
    });
  });
  await new Promise<void>((resolve, reject) => {
    server.once("error", reject);
    server.listen(0, "127.0.0.1", () => {
      server.off("error", reject);
      resolve();
    });
  });
  const address = server.address();
  if (address === null || typeof address === "string") throw new Error("the scripted embedding endpoint has no TCP address");
  const seen = (marker: string): Promise<void> => {
    if (arrived.some((input) => input.includes(marker))) return Promise.resolve();
    return new Promise<void>((resolve) => watches.push({ marker, arrived: resolve }));
  };
  return {
    port: address.port,
    seen,
    hold: (marker) => {
      let resolve = (): void => {};
      const released = new Promise<void>((done) => { resolve = done; });
      const hold: Hold = {
        marker,
        released,
        release: () => {
          const at = holds.indexOf(hold);
          if (at >= 0) holds.splice(at, 1);
          resolve();
        },
      };
      holds.push(hold);
      return { arrived: () => seen(marker), release: hold.release };
    },
    close: async () => {
      for (const hold of [...holds]) hold.release();
      const closed = new Promise<void>((resolve) => server.close(() => resolve()));
      server.closeAllConnections();
      await closed;
    },
  };
}

/** Bounds of the endpoint block, as in production; the deadline is far above a hold's length in any case. */
const DEADLINE_MS = 30_000;
const MAX_RESPONSE_BYTES = 1_048_576;
const MAX_BATCH = 16;
const MAX_INPUT_BYTES = 16_384;
const MAX_REQUEST_BYTES = 262_144;

/** The server's `retrieval.embedding` block for this endpoint on `port`; `credentialFile` is empty (no credential). */
export function scriptedEmbeddingConfig(port: number, credentialFile: string): Record<string, string | number | boolean> {
  return {
    operationUrl: `http://127.0.0.1:${port}/v1/embeddings`, model: SCRIPTED_MODEL, revision: SCRIPTED_REVISION, dimensions: DIMENSIONS,
    sendDimensions: false, documentPrefix: DOCUMENT_PREFIX, queryPrefix: QUERY_PREFIX, normalization: "cosine", credentialFile,
    deadlineMs: DEADLINE_MS, maxResponseBytes: MAX_RESPONSE_BYTES, maxBatch: MAX_BATCH, maxInputBytes: MAX_INPUT_BYTES, maxRequestBytes: MAX_REQUEST_BYTES,
  };
}

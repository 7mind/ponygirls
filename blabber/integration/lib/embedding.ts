/**
 * Part C, search by meaning: the contract suite's scripted embedding endpoint (`contract-suite/src/embedding/endpoint.ts`,
 * the vectors of `scripted.ts`) on the namespace's loopback, behind a recorder of the driver's. The run's second
 * rendering names the recorder's port as `retrieval.embedding.operationUrl`; the recorder passes every request on to the
 * suite's endpoint unchanged and its answer back unchanged, and keeps the whole of every request it received (its method,
 * path, headers and body, and every string of the body's JSON, keys included) in memory, in order of arrival, so that a
 * scenario can tell whether a marker reached the endpoint, in any field or as part of a chunk, and in which arrivals.
 * What it keeps holds message texts: it is never printed or journaled; a scenario asks only which markers are among it
 * and in how many requests or strings.
 * Indexing is waited for through the endpoint's own events (`seen`), as the suite does.
 */
import { createServer, request as httpRequest, type IncomingMessage, type Server } from "node:http";
import { within } from "./deadline.ts";
import { requireNotPilotPort } from "./environment.ts";
import { startScriptedEmbedding, type ScriptedEmbedding } from "../../contract-suite/src/embedding/endpoint.ts";

async function bodyOf(message: IncomingMessage): Promise<Buffer> {
  const chunks: Buffer[] = [];
  for await (const chunk of message) chunks.push(chunk as Buffer);
  return Buffer.concat(chunks);
}

/** Every string of a JSON value, object keys included (none when the body is not JSON). */
function stringsOf(text: string): string[] {
  let parsed: unknown;
  try { parsed = JSON.parse(text); } catch { return []; }
  const out: string[] = [];
  const walk = (value: unknown): void => {
    if (typeof value === "string") out.push(value);
    else if (Array.isArray(value)) value.forEach(walk);
    else if (typeof value === "object" && value !== null) for (const [key, item] of Object.entries(value)) { out.push(key); walk(item); }
  };
  walk(parsed);
  return out;
}

/** One request the recorder received, whole. */
interface Received {
  /** The request line, the headers and the body as received, then every string of the body's JSON (decoded). */
  text: string;
  /** Every string of the body's JSON (decoded), each a document or query input or another field. */
  strings: string[];
}

/** Which of a message's markers a range of requests holds (by their positions in the message's list: never a value). */
export interface Holding {
  /** Positions of the markers found, ascending. */
  markers: number[];
  /** Requests that hold at least one. */
  requests: number;
  /** Strings of the bodies' JSON that hold at least one, and whether one of them holds every marker. */
  strings: number;
  oneHoldsAll: boolean;
}

export class RecordedEmbedding {
  /** Every request the recorder received, whole, in order of arrival. Never printed. */
  private readonly received: Received[] = [];
  private arrivalWaiters: Array<() => void> = [];
  private failures = 0;

  private constructor(private readonly endpoint: ScriptedEmbedding, private readonly server: Server, readonly port: number) {}

  static async start(): Promise<RecordedEmbedding> {
    const endpoint = await startScriptedEmbedding();
    let recorder: RecordedEmbedding | null = null;
    const server = createServer((incoming, outgoing) => {
      void (async () => {
        const body = await bodyOf(incoming);
        recorder!.record(incoming, body);
        const answer = await new Promise<{ status: number; type: string; body: Buffer }>((resolve, reject) => {
          const forwarded = httpRequest({ host: "127.0.0.1", port: endpoint.port, method: incoming.method, path: incoming.url,
            headers: { "Content-Type": incoming.headers["content-type"] ?? "application/json", "Content-Length": String(body.length) } }, (response) => {
            void bodyOf(response).then((bytes) => resolve({ status: response.statusCode ?? 0, type: response.headers["content-type"] ?? "application/json", body: bytes }), reject);
          });
          forwarded.on("error", reject);
          forwarded.end(body);
        });
        outgoing.writeHead(answer.status, { "Content-Type": answer.type }).end(answer.body);
      })().catch(() => {
        recorder!.failures += 1;
        if (!outgoing.headersSent) outgoing.writeHead(502).end(); else outgoing.destroy();
      });
    });
    await new Promise<void>((resolve, reject) => {
      server.once("error", reject);
      server.listen(0, "127.0.0.1", () => { server.off("error", reject); resolve(); });
    });
    const address = server.address();
    if (address === null || typeof address === "string") throw new Error("the embedding recorder has no TCP address");
    requireNotPilotPort(endpoint.port, "the scripted embedding endpoint");
    requireNotPilotPort(address.port, "the embedding recorder");
    recorder = new RecordedEmbedding(endpoint, server, address.port);
    return recorder;
  }

  private record(incoming: IncomingMessage, body: Buffer): void {
    const text = body.toString("utf8");
    const strings = stringsOf(text);
    const head = [`${incoming.method ?? ""} ${incoming.url ?? ""}`, ...incoming.rawHeaders];
    this.received.push({ text: [...head, text, ...strings].join("\n"), strings });
    for (const wake of [...this.arrivalWaiters]) wake();
  }

  /** Resolves once a document input holding `marker` arrived at the suite's endpoint (its own event). */
  seen(marker: string): Promise<void> { return this.endpoint.seen(marker); }

  /** How many requests the recorder has received so far: a position in the order of arrival. */
  get arrivals(): number { return this.received.length; }

  /** Which of `markers` the requests from position `from` to `to` (excluded) hold, anywhere in them. */
  holding(markers: readonly string[], from: number, to: number = this.received.length): Holding {
    const range = this.received.slice(from, to);
    const found = markers.flatMap((marker, position) => range.some((request) => request.text.includes(marker)) ? [position] : []);
    const strings = range.flatMap((request) => request.strings).filter((item) => markers.some((marker) => item.includes(marker)));
    return {
      markers: found,
      requests: range.filter((request) => markers.some((marker) => request.text.includes(marker))).length,
      strings: strings.length,
      oneHoldsAll: strings.some((item) => markers.every((marker) => item.includes(marker))),
    };
  }

  /** Resolves with the position of the first request at or after `from` that holds one of `markers` (an event of the
   * recorder), or fails with `message` once `ms` pass first; its waiter is removed either way. */
  async arrival(markers: readonly string[], from: number, ms: number, message: string): Promise<number> {
    const find = (): number => this.received.findIndex((request, index) => index >= from && markers.some((marker) => request.text.includes(marker)));
    let wake: (() => void) | null = null;
    const found = new Promise<number>((resolve) => {
      wake = () => { const index = find(); if (index >= 0) resolve(index); };
      this.arrivalWaiters.push(wake);
      wake();
    });
    try { return await within(found, ms, message); } finally { this.arrivalWaiters = this.arrivalWaiters.filter((waiter) => waiter !== wake); }
  }

  /** Requests the recorder could not pass on (none expected). */
  get relayFailures(): number { return this.failures; }

  async close(): Promise<void> {
    const closed = new Promise<void>((resolve) => this.server.close(() => resolve()));
    this.server.closeAllConnections();
    await closed;
    await this.endpoint.close();
  }
}

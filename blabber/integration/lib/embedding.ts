/**
 * Part C, search by meaning: the contract suite's scripted embedding endpoint (`contract-suite/src/embedding/endpoint.ts`,
 * the vectors of `scripted.ts`) on the namespace's loopback, behind a recorder of the driver's. The run's second
 * rendering names the recorder's port as `retrieval.embedding.operationUrl`; the recorder passes every request on to the
 * suite's endpoint unchanged and its answer back unchanged, and keeps every input string it carried (documents and
 * queries) in memory, so that a scenario can tell that a marker never reached the endpoint. What it keeps holds message
 * texts: it is never printed or journaled; a scenario asks only whether a marker is among it, or how often.
 * Indexing is waited for through the endpoint's own events (`seen`), as the suite does.
 */
import { createServer, request as httpRequest, type IncomingMessage, type Server } from "node:http";
import { startScriptedEmbedding, type ScriptedEmbedding } from "../../contract-suite/src/embedding/endpoint.ts";

async function bodyOf(message: IncomingMessage): Promise<Buffer> {
  const chunks: Buffer[] = [];
  for await (const chunk of message) chunks.push(chunk as Buffer);
  return Buffer.concat(chunks);
}

function inputsOf(body: Buffer): string[] {
  try {
    const parsed = JSON.parse(body.toString("utf8")) as { input?: unknown };
    return Array.isArray(parsed.input) ? parsed.input.filter((item): item is string => typeof item === "string") : [];
  } catch {
    return [];
  }
}

export class RecordedEmbedding {
  /** Every input string the endpoint was sent, in order of arrival. Never printed. */
  private readonly inputs: string[] = [];
  private failures = 0;

  private constructor(private readonly endpoint: ScriptedEmbedding, private readonly server: Server, readonly port: number) {}

  static async start(): Promise<RecordedEmbedding> {
    const endpoint = await startScriptedEmbedding();
    let recorder: RecordedEmbedding | null = null;
    const server = createServer((incoming, outgoing) => {
      void (async () => {
        const body = await bodyOf(incoming);
        recorder!.inputs.push(...inputsOf(body));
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
    recorder = new RecordedEmbedding(endpoint, server, address.port);
    return recorder;
  }

  /** Resolves once a document input holding `marker` arrived at the suite's endpoint (its own event). */
  seen(marker: string): Promise<void> { return this.endpoint.seen(marker); }

  /** How many inputs that hold `marker` the endpoint was sent (documents and queries). */
  count(marker: string): number { return this.inputs.filter((input) => input.includes(marker)).length; }

  /** Requests the recorder could not pass on (none expected). */
  get relayFailures(): number { return this.failures; }

  async close(): Promise<void> {
    const closed = new Promise<void>((resolve) => this.server.close(() => resolve()));
    this.server.closeAllConnections();
    await closed;
    await this.endpoint.close();
  }
}

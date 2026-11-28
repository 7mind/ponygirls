/**
 * The scripted model provider of part B (README "Agent sessions"): an OpenAI-compatible chat-completions endpoint on the
 * namespace's loopback that the run's Pi sessions are configured to use (`models.json` of each session's agent
 * directory). It records every request it receives, by the model the session was started with (one model id per
 * session), and answers each by the scenario's script: a text, a call of a tool, or an answer held open until the
 * scenario releases it or the client goes away (an abort). No request leaves the namespace; no credential exists.
 * What it records holds message texts: it is kept in memory and never printed or journaled (only counts are).
 */
import { createServer, type IncomingMessage, type Server, type ServerResponse } from "node:http";
import { within } from "./deadline.ts";

export const PROVIDER_NAME = "scripted";
/** The chat-completions route under the provider's `baseUrl` (`…/v1`), as the OpenAI client of Pi requests it. */
const ROUTE = "/v1/chat/completions";
const BODY_LIMIT_BYTES = 16 * 1024 * 1024;

/** One message of a request as Pi sends it (content flattened to its text parts). */
export interface ChatMessage { role: string; text: string; toolCallNames: string[] }
export interface ProviderRequest { model: string; at: number; messages: ChatMessage[]; tools: string[] }

export type Reply =
  | { kind: "text"; text: string }
  | { kind: "tool"; name: string; arguments: Record<string, unknown> }
  /** The answer's headers are sent and the stream stays open until `release` settles or the client closes it. */
  | { kind: "hold"; release: Promise<void> };
export type Script = (request: ProviderRequest, index: number) => Reply | Promise<Reply>;

const DEFAULT_REPLY: Reply = { kind: "text", text: "Noted." };

function flatten(content: unknown): string {
  if (typeof content === "string") return content;
  if (Array.isArray(content)) return content.map((part) => (part !== null && typeof part === "object" && typeof (part as { text?: unknown }).text === "string" ? (part as { text: string }).text : "")).join("\n");
  return "";
}

export class ScriptedProvider {
  private readonly recorded = new Map<string, ProviderRequest[]>();
  private readonly scripts = new Map<string, Script>();
  private waiters: Array<() => void> = [];
  private readonly open = new Set<ServerResponse>();
  private calls = 0;

  private constructor(private readonly server: Server, readonly port: number) {}

  static async start(): Promise<ScriptedProvider> {
    let provider: ScriptedProvider | null = null;
    const server = createServer((request, response) => { void provider!.handle(request, response); });
    const port = await new Promise<number>((resolve, reject) => {
      server.once("error", reject);
      server.listen(0, "127.0.0.1", () => {
        const address = server.address();
        if (address === null || typeof address === "string") reject(new Error("the provider has no port")); else resolve(address.port);
      });
    });
    provider = new ScriptedProvider(server, port);
    return provider;
  }

  get baseUrl(): string { return `http://127.0.0.1:${this.port}/v1`; }

  /** The script of a session's model; without one, every request is answered with a short text. */
  script(model: string, script: Script): void { this.scripts.set(model, script); }

  requests(model: string): ProviderRequest[] { return this.recorded.get(model) ?? []; }

  /** Resolves with the request of `model` at `index` (0-based) once it arrived; fails at the deadline. */
  async request(model: string, index: number, ms: number, what: string): Promise<ProviderRequest> {
    const arrived = (): ProviderRequest | undefined => this.requests(model)[index];
    if (arrived() !== undefined) return arrived()!;
    let wake: (() => void) | null = null;
    const done = new Promise<ProviderRequest>((resolve) => {
      wake = () => { const found = arrived(); if (found !== undefined) resolve(found); };
      this.waiters.push(wake);
    });
    try { return await within(done, ms, `no request reached the provider: ${what}`); } finally { this.waiters = this.waiters.filter((waiter) => waiter !== wake); }
  }

  private async handle(request: IncomingMessage, response: ServerResponse): Promise<void> {
    const chunks: Buffer[] = [];
    let size = 0;
    for await (const chunk of request) { size += (chunk as Buffer).length; if (size > BODY_LIMIT_BYTES) { response.writeHead(413).end(); return; } chunks.push(chunk as Buffer); }
    if (request.method !== "POST" || request.url !== ROUTE) { response.writeHead(404, { "Content-Type": "application/json" }).end('{"error":{"message":"not found"}}'); return; }
    const body = JSON.parse(Buffer.concat(chunks).toString("utf8")) as { model: string; messages: Array<{ role: string; content: unknown; tool_calls?: Array<{ function: { name: string } }> }>; tools?: Array<{ function: { name: string } }> };
    const recorded: ProviderRequest = {
      model: body.model, at: Date.now(),
      messages: body.messages.map((message) => ({ role: message.role, text: flatten(message.content), toolCallNames: (message.tool_calls ?? []).map((call) => call.function.name) })),
      tools: (body.tools ?? []).map((tool) => tool.function.name),
    };
    const list = this.recorded.get(body.model) ?? [];
    list.push(recorded);
    this.recorded.set(body.model, list);
    for (const wake of [...this.waiters]) wake();
    const script = this.scripts.get(body.model);
    const reply = script === undefined ? DEFAULT_REPLY : await script(recorded, list.length - 1);
    this.calls += 1;
    const id = `scripted-${this.calls}`;
    response.writeHead(200, { "Content-Type": "text/event-stream", "Cache-Control": "no-cache", Connection: "keep-alive" });
    this.open.add(response);
    response.once("close", () => this.open.delete(response));
    const send = (choice: Record<string, unknown> | null, usage?: Record<string, number>) => {
      if (response.writableEnded || response.destroyed) return;
      response.write(`data: ${JSON.stringify({ id, object: "chat.completion.chunk", created: Math.floor(Date.now() / 1000), model: body.model, choices: choice === null ? [] : [choice], ...(usage === undefined ? {} : { usage }) })}\n\n`);
    };
    if (reply.kind === "hold") {
      const closed = new Promise<void>((resolve) => response.once("close", () => resolve()));
      await Promise.race([reply.release, closed]);
      if (response.destroyed) return;
      send({ index: 0, delta: { role: "assistant", content: "Released." }, finish_reason: null });
      send({ index: 0, delta: {}, finish_reason: "stop" });
    } else if (reply.kind === "text") {
      send({ index: 0, delta: { role: "assistant", content: reply.text }, finish_reason: null });
      send({ index: 0, delta: {}, finish_reason: "stop" });
    } else {
      send({ index: 0, delta: { role: "assistant", tool_calls: [{ index: 0, id: `call_${this.calls}`, type: "function", function: { name: reply.name, arguments: JSON.stringify(reply.arguments) } }] }, finish_reason: null });
      send({ index: 0, delta: {}, finish_reason: "tool_calls" });
    }
    send(null, { prompt_tokens: 1, completion_tokens: 1, total_tokens: 2 });
    if (!response.destroyed) response.end("data: [DONE]\n\n");
  }

  async close(): Promise<void> {
    for (const response of this.open) response.destroy();
    await new Promise<void>((resolve) => this.server.close(() => resolve()));
  }
}

/** The text of every message of `role` in a request, in order. */
export const texts = (request: ProviderRequest, role: string): string[] => request.messages.filter((message) => message.role === role).map((message) => message.text);
/** Whether any message of the request holds `value`. */
export const holds = (request: ProviderRequest, value: string): boolean => request.messages.some((message) => message.text.includes(value));

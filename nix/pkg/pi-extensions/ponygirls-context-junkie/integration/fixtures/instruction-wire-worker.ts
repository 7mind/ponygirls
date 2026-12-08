import assert from "node:assert/strict";
import { randomUUID } from "node:crypto";
import { appendFileSync, readFileSync } from "node:fs";

interface ReadArgs { path: string }
interface SpawnArgs {
  task_name: string;
  message: string;
  isolation: "none";
  profile: "reader";
  context_files: string[];
}
interface WaitArgs { condition: "all_settled" }
export type Reply =
  | { tool: "read"; args: ReadArgs }
  | { tool: "spawn_agent"; args: SpawnArgs }
  | { tool: "wait_agent"; args: WaitArgs }
  | { text: string; inputTokens?: number };

interface WireText { type: "input_text" | "output_text"; text: string; annotations?: unknown[] }
interface WireMessage {
  type?: "message";
  role: "user" | "assistant";
  content: WireText[];
  id?: string;
  status?: "completed";
}
interface WireCall {
  type: "function_call";
  id: string;
  call_id: string;
  name: string;
  arguments: string;
  status: "completed";
}
export interface WireResult { type: "function_call_output"; call_id: string; output: string }
interface WireTools { type: "additional_tools"; role: "developer"; tools: readonly unknown[] }
export interface WireDeveloper { type?: "message"; role: "developer"; content: string }
export type WireItem = WireMessage | WireCall | WireResult | WireTools | WireDeveloper;
type AssistantItem = WireMessage | WireCall;

interface WireRequest {
  type: "response.create";
  model: string;
  input: WireItem[];
  previous_response_id?: string;
}
export interface WireExchange {
  pid: number;
  connection: string;
  request: WireRequest;
  responseId: string;
  assistant: AssistantItem;
}

async function runFixture(): Promise<void> {
  const DEFAULT_INPUT_TOKENS = 110;
  const OUTPUT_TOKENS = 9;
  const CONNECTING = 0;
  const OPEN = 1;
  const CLOSED = 3;

  const tracePath = process.env["INSTRUCTION_WIRE_TRACE"];
  const replyPlan = process.env["INSTRUCTION_WIRE_PLAN"];
  assert.ok(tracePath && replyPlan, "instruction wire fixture has no trace or reply plan");
  const trace = tracePath;
  const replies: Reply[] = JSON.parse(replyPlan);
  let nextReply = readFileSync(trace, "utf8").split("\n").filter(Boolean).length;

  globalThis.fetch = async () => { throw new Error("instruction wire fixture forbids HTTP"); };
  class ScriptedSocket extends EventTarget {
    readonly connection = randomUUID();
    readyState = CONNECTING;

    constructor(url: string) {
      super();
      assert.equal(new URL(url).origin, "wss://instruction-wire.invalid");
      queueMicrotask(() => {
        this.readyState = OPEN;
        this.dispatchEvent(new Event("open"));
      });
    }

    close(): void {
      this.readyState = CLOSED;
      this.dispatchEvent(new CloseEvent("close", { code: 1000 }));
    }

    send(text: string): void {
      const request: WireRequest = JSON.parse(text);
      assert.equal(request.type, "response.create");
      assert.ok(Array.isArray(request.input));
      assert.equal("instructions" in request, false, "Codex sends instructions in input, not a top-level field");
      const reply = replies[nextReply++];
      assert.ok(reply, `unexpected provider request ${nextReply}`);
      const suffix = `${process.pid}_${nextReply}`;
      const responseId = `resp_${suffix}`;
      const assistant: AssistantItem = "tool" in reply
        ? { type: "function_call", id: `fc_${suffix}`, call_id: `call_${suffix}`, name: reply.tool, arguments: JSON.stringify(reply.args), status: "completed" }
        : { type: "message", role: "assistant", content: [{ type: "output_text", text: reply.text, annotations: [] }], status: "completed", id: `msg_${suffix}` };
      const exchange: WireExchange = { pid: process.pid, connection: this.connection, request, responseId, assistant };
      appendFileSync(trace, JSON.stringify(exchange) + "\n");
      const inputTokens = "tool" in reply ? DEFAULT_INPUT_TOKENS : reply.inputTokens ?? DEFAULT_INPUT_TOKENS;
      const response = { id: responseId, status: "completed", output: [assistant], usage: { input_tokens: inputTokens, output_tokens: OUTPUT_TOKENS, total_tokens: inputTokens + OUTPUT_TOKENS } };
      setImmediate(() => {
        for (const event of [
          { type: "response.created", response: { id: responseId, status: "in_progress", output: [] } },
          { type: "response.output_item.added", output_index: 0, item: assistant },
          { type: "response.output_item.done", output_index: 0, item: assistant },
          { type: "response.completed", response },
        ]) this.dispatchEvent(new MessageEvent("message", { data: JSON.stringify(event) }));
      });
    }
  }
  Object.defineProperty(globalThis, "WebSocket", { value: ScriptedSocket, configurable: true, writable: true });
  await import("../../../ponygirls-subagents/src/worker.ts");
}

await runFixture();

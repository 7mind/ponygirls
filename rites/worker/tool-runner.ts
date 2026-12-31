// The sandboxed tool-runner: executes exactly one built-in Pi tool inside
// the bubblewrap sandbox against /workspace. Receives only the tool name
// (argv) and the validated tool parameters (stdin); never any host SDK
// context, model runtime, credentials or configuration. Emits exactly one
// length-prefixed UEBA ToolResult on stdout and exits.

import {
  createBashTool,
  createEditTool,
  createFindTool,
  createGrepTool,
  createLsTool,
  createReadTool,
  createWriteTool,
} from "@earendil-works/pi-coding-agent";
import type { AgentToolResult } from "@earendil-works/pi-agent-core";
import process from "node:process";
import { format } from "node:util";
import { SANDBOX_WORKSPACE } from "./sandbox.js";
import { FrameTooLarge } from "../protocol/protocol.js";
import { type BuiltinToolName, decodeToolRequest, encodeToolError, encodeToolResult, isBuiltinTool, MAX_TOOL_PARAMS_BYTES } from "./tool-wire.js";

const EXIT_OK = 0;
const EXIT_CRASH = 70;

const TOOL_CALL_ID = "rites-tool-runner";

function redirectConsole(): void {
  const write = (parts: unknown[]): void => {
    process.stderr.write(`${parts.map(part => format(part)).join(" ")}\n`);
  };
  const consoleShim = {
    log: (...parts: unknown[]) => write(parts),
    info: (...parts: unknown[]) => write(parts),
    debug: (...parts: unknown[]) => write(parts),
    warn: (...parts: unknown[]) => write(parts),
    error: (...parts: unknown[]) => write(parts),
  };
  Object.assign(globalThis, { console: consoleShim });
}

// The child pipe can be nonblocking in both directions. Wait for EOF so
// extra input is rejected before the tool has any effect.
async function readRequest(name: BuiltinToolName): Promise<object> {
  const chunks: Buffer[] = [];
  let received = 0;
  for await (const chunk of process.stdin) {
    received += chunk.byteLength;
    if (received > MAX_TOOL_PARAMS_BYTES) throw new FrameTooLarge();
    chunks.push(chunk);
  }
  return decodeToolRequest(name, Buffer.concat(chunks, received));
}

async function emit(encode: () => Uint8Array): Promise<never> {
  let frame: Uint8Array;
  try {
    frame = encode();
  } catch (error) {
    if (!(error instanceof FrameTooLarge)) process.exit(EXIT_CRASH);
    frame = encodeToolError("tool result exceeded the size bound");
  }
  // Node's child pipe may be nonblocking. Let the stream handle short writes
  // and backpressure; never exit early or append a fallback to partial output.
  await new Promise<void>((resolve, reject) => {
    process.stdout.once("error", reject);
    process.stdout.end(frame, resolve);
  });
  process.exit(EXIT_OK);
}

async function main(): Promise<never> {
  redirectConsole();
  const argv = process.argv.slice(2);
  if (argv.length !== 2) {
    process.stderr.write("tool-runner: usage: main.js TOOL_NAME REMAINING_MS\n");
    process.exit(EXIT_CRASH);
  }
  const toolName = argv[0];
  const remainingMsRaw = Number.parseInt(argv[1], 10);
  if (!Number.isInteger(remainingMsRaw) || remainingMsRaw <= 0) {
    process.stderr.write("tool-runner: invalid remaining budget\n");
    process.exit(EXIT_CRASH);
  }
  if (!isBuiltinTool(toolName)) return emit(() => encodeToolError("unknown tool"));
  let params: object;
  try {
    params = await readRequest(toolName);
  } catch {
    return emit(() => encodeToolError("invalid or oversized tool parameters"));
  }
  const tool = createTool(toolName);
  const budget = new AbortController();
  const timer = setTimeout(() => budget.abort(), remainingMsRaw);
  process.on("uncaughtException", error => {
    process.stderr.write(`tool-runner: uncaught ${error.name}\n`);
    process.exit(EXIT_CRASH);
  });
  process.on("unhandledRejection", reason => {
    const name = reason instanceof Error ? reason.name : typeof reason;
    process.stderr.write(`tool-runner: unhandled rejection ${name}\n`);
    process.exit(EXIT_CRASH);
  });
  let result: AgentToolResult<unknown>;
  try {
    result = await tool.execute(TOOL_CALL_ID, params as never, budget.signal);
  } catch (error) {
    const message = error instanceof Error ? error.message : "tool execution failed";
    return emit(() => encodeToolError(message));
  } finally {
    clearTimeout(timer);
  }
  return emit(() => encodeToolResult(toolName, result));
}

function createTool(toolName: BuiltinToolName) {
  switch (toolName) {
    case "read":
      return createReadTool(SANDBOX_WORKSPACE);
    case "bash":
      return createBashTool(SANDBOX_WORKSPACE);
    case "edit":
      return createEditTool(SANDBOX_WORKSPACE);
    case "write":
      return createWriteTool(SANDBOX_WORKSPACE);
    case "grep":
      return createGrepTool(SANDBOX_WORKSPACE);
    case "find":
      return createFindTool(SANDBOX_WORKSPACE);
    case "ls":
      return createLsTool(SANDBOX_WORKSPACE);
  }
}

void main().catch(() => process.exit(EXIT_CRASH));

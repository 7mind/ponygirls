// The sandbox receives one validated tool call, not the SDK execution context.
// Generated JSON codecs below only project local SDK objects into DTOs. The
// pipes carry exactly one length-prefixed compact UEBA value in each direction.
import type { AgentToolResult } from "@earendil-works/pi-agent-core";
import type { JsonObject, Usage } from "@earendil-works/pi-ai";
import { BaboonCodecContext } from "../generated/typescript/BaboonSharedRuntime.js";
import * as wire from "../generated/typescript/rites/tools/index.js";
import { decodeFrame, encodeFrame, ProtocolError } from "../protocol/protocol.js";

export const MAX_TOOL_PARAMS_BYTES = 8 * 1024 * 1024;
export const MAX_TOOL_RESULT_BYTES = 16 * 1024 * 1024;

const requests = {
  read: wire.ToolRequest_Read, bash: wire.ToolRequest_Bash, edit: wire.ToolRequest_Edit,
  write: wire.ToolRequest_Write, grep: wire.ToolRequest_Grep, find: wire.ToolRequest_Find, ls: wire.ToolRequest_Ls,
} as const;
export type BuiltinToolName = keyof typeof requests;

const details = {
  read: wire.ToolDetails_Read, bash: wire.ToolDetails_Bash, edit: wire.ToolDetails_Edit,
  write: undefined, grep: wire.ToolDetails_Grep, find: wire.ToolDetails_Find, ls: wire.ToolDetails_Ls,
} as const;

export function isBuiltinTool(name: string): name is BuiltinToolName {
  return Object.hasOwn(requests, name);
}

function invalid(): never {
  throw new ProtocolError("invalid-frame");
}

function fields(value: unknown): Record<string, unknown> {
  if (value === null || typeof value !== "object" || Array.isArray(value)) invalid();
  return value as Record<string, unknown>;
}

// Restore absent SDK optionals as absent, not null. Only use on fresh objects.
function defined<T extends object>(value: T): T {
  for (const [key, member] of Object.entries(value)) {
    if (member === undefined) Reflect.deleteProperty(value, key);
  }
  return value;
}

export function encodeToolRequest(name: BuiltinToolName, params: unknown): Uint8Array {
  const args = fields(params);
  const request = requests[name].jsonCodec().decode(BaboonCodecContext.Default, args);
  const shape = request.toJSON();
  if (Object.keys(args).some(key => !Object.hasOwn(shape, key) || args[key] === null)) invalid();
  return encodeFrame(wire.ToolRequest.binCodec(), request, MAX_TOOL_PARAMS_BYTES);
}

export function decodeToolRequest(name: BuiltinToolName, frame: Uint8Array): object {
  const request = decodeFrame(wire.ToolRequest.binCodec(), frame, MAX_TOOL_PARAMS_BYTES);
  // The trusted argv selector and the packet must agree before any tool runs.
  if (!(request instanceof requests[name])) invalid();
  if (request instanceof wire.ToolRequest_Edit) {
    return { path: request.path, edits: request.edits.map(edit => edit.toJSON()) };
  }
  return defined(request.toJSON());
}

function toDetails(name: BuiltinToolName, value: unknown): wire.ToolDetails | undefined {
  if (value === undefined) return undefined;
  const type = details[name];
  if (type === undefined) invalid();
  const input = fields(value);
  let truncation;
  if (input.truncation !== undefined) {
    const t = fields(input.truncation);
    const truncatedBy = t.truncatedBy === "bytes" ? wire.TruncationLimit.Bytes
      : t.truncatedBy === "lines" ? wire.TruncationLimit.Lines : t.truncatedBy === null ? undefined : invalid();
    truncation = { ...t, truncatedBy };
  }
  const result = type.jsonCodec().decode(BaboonCodecContext.Default, { ...input, truncation });
  const shape = result.toJSON();
  if (Object.keys(input).some(key => !Object.hasOwn(shape, key))) invalid();
  return result;
}

function fromDetails(name: BuiltinToolName, value: wire.ToolDetails | undefined): unknown {
  if (value === undefined) return undefined;
  const type = details[name];
  if (type === undefined || !(value instanceof type)) invalid();
  const result = defined(value.toJSON());
  if ("truncation" in value && value.truncation !== undefined) {
    const t = value.truncation;
    result.truncation = { ...t.toJSON(), truncatedBy: t.truncatedBy?.toLowerCase() ?? null };
  }
  return result;
}

function toOutput(name: BuiltinToolName, value: AgentToolResult<unknown>["structuredContent"]): wire.ToolOutput | undefined {
  if (value === undefined) return undefined;
  if (name === "read" && typeof value === "string") return new wire.ToolOutput_ReadText(value);
  const object = fields(value);
  if (name === "read" && object.type === "image") {
    return wire.ToolOutput_ReadImage.jsonCodec().decode(BaboonCodecContext.Default, {
      image: { base64: object.data, mimeType: object.mimeType }, note: object.note,
    });
  }
  if (name === "bash") {
    return wire.ToolOutput_Bash.jsonCodec().decode(BaboonCodecContext.Default, {
      output: object.output, truncated: object.truncated, fullOutputPath: object.full_output_path,
      fullOutputError: object.full_output_error, exitCode: object.exit_code, wallTimeSeconds: object.wall_time_seconds,
    });
  }
  return invalid();
}

function fromOutput(name: BuiltinToolName, value: wire.ToolOutput): AgentToolResult<unknown>["structuredContent"] {
  if (value instanceof wire.ToolOutput_Bash) {
    if (name !== "bash") invalid();
    const output: JsonObject = {
      output: value.output, truncated: value.truncated, exit_code: value.exitCode, wall_time_seconds: value.wallTimeSeconds,
    };
    if (value.fullOutputPath !== undefined) output.full_output_path = value.fullOutputPath;
    if (value.fullOutputError !== undefined) output.full_output_error = value.fullOutputError;
    return output;
  }
  if (name !== "read") invalid();
  if (value instanceof wire.ToolOutput_ReadText) return value.text;
  return { type: "image", data: value.image.base64, mimeType: value.image.mimeType, note: value.note };
}

function fromUsage(value: wire.ToolUsage): Usage {
  const { input, output, cacheRead, cacheWrite, cacheWrite1h, reasoning, imageOutput, totalTokens, cost } = value;
  return defined({
    input, output, cacheRead, cacheWrite, cacheWrite1h, reasoning, imageOutput, totalTokens,
    cost: defined({ input: cost.input, output: cost.output, cacheRead: cost.cacheRead, cacheWrite: cost.cacheWrite,
      total: cost.total, totalFromProvider: cost.totalFromProvider }),
  });
}

export function encodeToolError(message: string): Uint8Array {
  const result = new wire.ToolResult(message, undefined, undefined, undefined, undefined, undefined, true, undefined);
  return encodeFrame(wire.ToolResult.binCodec(), result, MAX_TOOL_RESULT_BYTES);
}

export function encodeToolResult(name: BuiltinToolName, result: AgentToolResult<unknown>): Uint8Array {
  // Final built-in results are one text block plus, for an image read, one
  // image. Fail closed if a later SDK adds a shape we cannot faithfully send.
  const [text, image] = result.content;
  if (text?.type !== "text" || result.content.length > 2 ||
      (image !== undefined && (name !== "read" || image.type !== "image"))) invalid();
  const value = new wire.ToolResult(
    text.text, text.textSignature, image === undefined ? undefined : new wire.ToolImage(image.data, image.mimeType),
    toDetails(name, result.details), toOutput(name, result.structuredContent),
    result.usage === undefined ? undefined : wire.ToolUsage.jsonCodec().decode(BaboonCodecContext.Default, result.usage),
    result.isError, result.terminate,
  );
  return encodeFrame(wire.ToolResult.binCodec(), value, MAX_TOOL_RESULT_BYTES);
}

export function decodeToolResult(name: BuiltinToolName, frame: Uint8Array): AgentToolResult<unknown> {
  const value = decodeFrame(wire.ToolResult.binCodec(), frame, MAX_TOOL_RESULT_BYTES);
  const result: AgentToolResult<unknown> = {
    content: [defined({ type: "text" as const, text: value.text, textSignature: value.textSignature })],
    details: fromDetails(name, value.details),
  };
  if (value.image !== undefined) {
    if (name !== "read") invalid();
    result.content.push({ type: "image", data: value.image.base64, mimeType: value.image.mimeType });
  }
  if (value.structuredContent !== undefined) result.structuredContent = fromOutput(name, value.structuredContent);
  if (value.usage !== undefined) result.usage = fromUsage(value.usage);
  if (value.isError !== undefined) result.isError = value.isError;
  if (value.terminate !== undefined) result.terminate = value.terminate;
  return result;
}

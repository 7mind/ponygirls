import { execFile } from "node:child_process";
import { realpathSync, statSync } from "node:fs";
import { dirname } from "node:path";
import { fileURLToPath } from "node:url";
import { isDeepStrictEqual } from "node:util";
import {
  resolveReadPath, resolveToCwd,
  type ContextWithSystemEvent, type ExtensionAPI, type ExtensionContext, type SessionEntry, type ToolExecutionEndEvent, type ToolExecutionStartEvent, type ToolResultEvent,
} from "@earendil-works/pi-coding-agent";
import type { AccessDirectory, ContextFile } from "../child-context/contract.ts";
import { directoryChain, directoryIdentity, type WorkspaceReaderInput } from "../child-context/filesystem.ts";
import { MAX_INSTRUCTION_BYTES, decodeInstruction, nestedInstructionGroups, renderProjectContextFile } from "./rules.ts";

export const SNAPSHOTS = "context-junkie.nested";
const READER = fileURLToPath(new URL("../child-context/workspace-reader.cjs", import.meta.url));

function snapshotData(entry: SessionEntry, sessionId: string, cwd: string) {
  if (entry.type !== "custom" || entry.customType !== SNAPSHOTS) return;
  const data = entry.data as { sessionId: string; cwd: string; files: ContextFile[] };
  if (data?.sessionId === sessionId && data.cwd === cwd) return data;
}

export function hasNestedSnapshots(entries: readonly SessionEntry[], sessionId: string, cwd: string): boolean {
  return entries.some(entry => snapshotData(entry, sessionId, cwd)?.files.length);
}

interface SnapshotBatch { id: string; timestamp: number; files: ContextFile[] }

function snapshotBatches(ctx: ExtensionContext, base: readonly ContextFile[]): SnapshotBatch[] {
  const seen = new Set(base.map(f => f.path));
  const batches: SnapshotBatch[] = [];
  const sessionId = ctx.sessionManager.getSessionId();
  for (const entry of ctx.sessionManager.getBranch()) {
    const data = snapshotData(entry, sessionId, ctx.cwd);
    if (!data) continue;
    const files: ContextFile[] = [];
    for (const file of data.files) {
      if (!seen.has(file.path)) { files.push(file); seen.add(file.path); }
    }
    if (files.length) batches.push({ id: entry.id, timestamp: Date.parse(entry.timestamp), files });
  }
  return batches;
}

export function nestedFiles(ctx: ExtensionContext, base: readonly ContextFile[]): ContextFile[] {
  return snapshotBatches(ctx, base).flatMap(batch => batch.files);
}

type Message = ContextWithSystemEvent["messages"][number];

function anchorKey(message: Message): string {
  const key = `${message.role}:${message.timestamp}`;
  return message.role === "toolResult" ? `${key}:${message.toolCallId}` : key;
}

export function projectNested(ctx: ExtensionContext, base: readonly ContextFile[], messages: Message[]) {
  const batches = snapshotBatches(ctx, base);
  const files = batches.flatMap(batch => batch.files);
  if (!files.length) return { files, messages };

  const positions = new Map<string, number[]>();
  for (const [index, message] of messages.entries()) {
    const key = anchorKey(message);
    const indices = positions.get(key);
    if (indices) indices.push(index);
    else positions.set(key, [index]);
  }
  const { entries } = ctx.sessionManager.buildSessionProjection();
  const kept = new Set(entries.map(entry => entry.sourceEntry.id));
  const byId = new Map(batches.map(batch => [batch.id, batch]));
  const inserts = new Map<number, Message[]>();
  let position = messages[0]?.role === "system" ? 1 : 0;
  function insert(batch: SnapshotBatch) {
    const message: Message = {
      role: "custom", customType: SNAPSHOTS, content: batch.files.map(renderProjectContextFile).join("\n\n"), display: false, timestamp: batch.timestamp,
    };
    const atPosition = inserts.get(position);
    if (atPosition) atPosition.push(message);
    else inserts.set(position, [message]);
  }
  for (const [index, entry] of entries.entries()) {
    for (const message of entry.messages) {
      const indices = positions.get(anchorKey(message));
      const matched = indices?.find(i => i >= position && (indices.length === 1 || isDeepStrictEqual(message, messages[i])));
      if (matched !== undefined) position = matched + 1;
    }
    if (index === 0 && entry.sourceEntry.type === "compaction") {
      for (const batch of batches) if (!kept.has(batch.id)) insert(batch);
    }
    const batch = byId.get(entry.sourceEntry.id);
    if (batch) insert(batch);
  }
  return { files, messages: [...messages.flatMap((message, i) => [...(inserts.get(i) ?? []), message]), ...(inserts.get(messages.length) ?? [])] };
}

function readNested(cwd: string, access: AccessDirectory, known: Set<string>, signal: AbortSignal): Promise<ContextFile[]> {
  return new Promise((accept, reject) => {
    const workdir = realpathSync.native(cwd);
    const groups = nestedInstructionGroups(directoryChain(workdir, access.path), known);
    if (!groups.length) { accept([]); return; }
    const child = execFile(process.execPath, [READER], { cwd: workdir, env: {}, timeout: 5000, signal, maxBuffer: 8 * MAX_INSTRUCTION_BYTES }, (error, stdout) => {
      if (error) { reject(error); return; }
      try { accept((JSON.parse(stdout) as ContextFile[]).map(decodeInstruction)); } catch (cause) { reject(cause); }
    });
    child.stdin!.on("error", reject);
    child.stdin!.end(JSON.stringify({ workdir, corridor: { kind: "access", directory: access, cwd: workdir }, groups, limit: MAX_INSTRUCTION_BYTES } satisfies WorkspaceReaderInput));
  });
}

export function isNativePathAccess(pi: ExtensionAPI, event: ToolExecutionStartEvent, codemode: ReadonlySet<string> | undefined): boolean {
  const { toolName, parentToolCallId } = event;
  if (parentToolCallId !== undefined && !codemode?.has(parentToolCallId)) return false;
  const tools = pi.getAllTools();
  const builtin = (name: string) => tools.some(t => t.name === name && t.sourceInfo.source === "builtin" && t.sourceInfo.path === `builtin:${name}`);
  return builtin(toolName) && (parentToolCallId === undefined || builtin("codemode"));
}

interface Call { name: string; parent: string | undefined; directory?: AccessDirectory; completed?: boolean }
export class MainTurn {
  private discovery: AbortController | undefined;
  private readonly calls = new Map<string, Call>();

  get discoverySignal(): AbortSignal | undefined { return this.discovery?.signal; }

  cancelDiscovery(): void {
    this.discovery?.abort();
    this.discovery = undefined;
    this.calls.clear();
  }

  start({ toolName: name, parentToolCallId: parent, toolCallId }: ToolExecutionStartEvent): void {
    this.discovery ??= new AbortController();
    this.calls.set(toolCallId, { name, parent });
  }

  stage(event: ToolResultEvent, ctx: ExtensionContext): void {
    const call = this.calls.get(event.toolCallId);
    if (!call || call.completed || event.isError || ctx.signal?.aborted || event.toolName !== call.name || event.parentToolCallId !== call.parent) return;
    const path = event.input.path ?? (["grep", "find", "ls"].includes(call.name) ? "." : undefined);
    if (typeof path !== "string") return;
    try {
      // Only write creates the path as spelled. The other stock tools look up existing entries.
      const resolvePath = call.name === "write" ? resolveToCwd : resolveReadPath;
      const real = realpathSync.native(resolvePath(path, ctx.cwd));
      call.directory = directoryIdentity(statSync(real).isDirectory() ? real : dirname(real));
    }
    catch { return; }
  }

  finish(event: ToolExecutionEndEvent): void {
    const call = this.calls.get(event.toolCallId);
    if (call?.directory && !event.isError && call.name === event.toolName && call.parent === event.parentToolCallId) call.completed = true;
    else this.calls.delete(event.toolCallId);
  }

  async flush(ctx: ExtensionContext, known: Set<string>, discoverySignal: AbortSignal, canDiscover: () => boolean): Promise<ContextFile[]> {
    const added: ContextFile[] = [];
    const signal = ctx.signal ? AbortSignal.any([ctx.signal, discoverySignal]) : discoverySignal;
    const targets = new Map([...this.calls.values()].flatMap(c => c.directory && c.completed ? [[JSON.stringify(c.directory), c.directory] as const] : []));
    for (const access of targets.values()) {
      if (signal.aborted || !canDiscover()) break;
      try {
        for (const file of await readNested(ctx.cwd, access, known, signal)) {
          known.add(file.path);
          added.push(file);
        }
      } catch { continue; }
    }
    return signal.aborted ? [] : added;
  }
}

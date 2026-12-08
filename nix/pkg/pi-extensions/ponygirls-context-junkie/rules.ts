import { closeSync, constants, fstatSync, openSync, readSync } from "node:fs";
import { basename, dirname, isAbsolute, join, relative, resolve, sep } from "node:path";
import { PROJECT_CONTEXT_FILE_NAMES } from "@earendil-works/pi-coding-agent";
import { ChildContextError, type ContextFile, type WorkspaceFileGroup } from "../child-context/contract.ts";

export const DISCOVERY_KEYS = ["nested", "worktree", "parent", "global"] as const;
export type Discovery = Record<typeof DISCOVERY_KEYS[number], boolean>;
export const DISCOVERY_OFF: Readonly<Discovery> = Object.freeze({ nested: false, worktree: false, parent: false, global: false });
export const MAX_INSTRUCTION_BYTES = 128 * 1024;
export type InstructionSource = "project" | "global";
const PATH_TOOLS = new Set(["read", "write", "edit", "grep", "find", "ls"]);

export function isPathTool(name: string): boolean { return PATH_TOOLS.has(name); }

export function discoveryGrants(root: Discovery, owner: Discovery): Discovery {
  return { nested: root.nested && owner.nested, worktree: root.worktree && owner.worktree, parent: root.parent && owner.parent, global: root.global && owner.global };
}

export function nestedInstructionGroups(directories: readonly string[], known: ReadonlySet<string>): WorkspaceFileGroup[] {
  return directories.slice(1).flatMap(directory => {
    const cached = PROJECT_CONTEXT_FILE_NAMES.findIndex(name => known.has(join(directory, name)));
    const names = cached < 0 ? PROJECT_CONTEXT_FILE_NAMES : PROJECT_CONTEXT_FILE_NAMES.slice(0, cached);
    return names.length ? [{ directory, names, required: false }] : [];
  });
}

export function decodeInstruction(file: ContextFile): ContextFile {
  return file.content.startsWith("\uFEFF") ? { path: file.path, content: file.content.slice(1) } : file;
}

export function renderProjectContextFile({ path, content }: ContextFile): string {
  return `<project_instructions path="${path}">\n${content}\n</project_instructions>`;
}

export function ownerSource(path: string, cwd: string, agentDir: string | undefined): InstructionSource | undefined {
  if (!isAbsolute(path) || resolve(path) !== path || !PROJECT_CONTEXT_FILE_NAMES.includes(basename(path))) return;
  if (agentDir && dirname(path) === resolve(agentDir)) return "global";
  const rel = relative(dirname(path), cwd);
  return rel !== ".." && !rel.startsWith(`..${sep}`) && !isAbsolute(rel) ? "project" : undefined;
}

export function trustedInstruction(dir: string | undefined): ContextFile[] {
  if (!dir) throw new ChildContextError("INVALID", "Agent directory unavailable for instruction discovery");
  for (const name of PROJECT_CONTEXT_FILE_NAMES) {
    const path = join(dir, name);
    let fd: number;
    try { fd = openSync(path, constants.O_RDONLY | constants.O_NONBLOCK); }
    catch (error) { if (["ENOENT", "EACCES", "ELOOP", "ENOTDIR"].includes((error as NodeJS.ErrnoException).code ?? "")) continue; throw error; }
    try {
      const st = fstatSync(fd);
      if (!st.isFile()) continue;
      if (st.size > MAX_INSTRUCTION_BYTES) throw new ChildContextError("INVALID", `Invalid instruction file: ${path}`);
      const bytes = Buffer.alloc(st.size + 1);
      const n = readSync(fd, bytes, 0, bytes.length, 0);
      if (n !== st.size) throw new ChildContextError("INVALID", `Instruction file changed during read: ${path}`);
      return [decodeInstruction({ path, content: bytes.toString("utf8", 0, n) })];
    } finally { closeSync(fd); }
  }
  return [];
}

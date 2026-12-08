import { realpathSync, statSync } from "node:fs";
import { isAbsolute, join, relative, sep } from "node:path";
import type { AccessDirectory, WorkspaceFileGroup } from "./contract.ts";

export function directoryIdentity(path: string): AccessDirectory {
  const st = statSync(path, { bigint: true });
  if (!st.isDirectory()) throw new Error("Expected a directory");
  return { path, dev: String(st.dev), ino: String(st.ino), birth: String(st.birthtimeNs) };
}
export function directoryChain(first: string, last: string): string[] {
  const path = relative(first, last);
  if (isAbsolute(path) || path === ".." || path.startsWith(`..${sep}`)) return [];
  const parts = path.split(sep).filter(Boolean);
  if (parts.length > 128) throw new Error("Workspace resource path too deep");
  const dirs = [first];
  for (const part of parts) dirs.push(join(dirs[dirs.length - 1]!, part));
  return dirs;
}
export function checkoutDirectories(root: string, cwd: string): string[] {
  const dirs = directoryChain(realpathSync.native(root), realpathSync.native(cwd));
  if (!dirs.length) throw new Error("Workspace resource checkout does not contain the allocated cwd");
  return dirs;
}
export interface WorkspaceAncestor { identity: AccessDirectory; paths: { path: string; scope: string }[] }
export type WorkspaceCorridor = { kind: "access"; directory: AccessDirectory; cwd: string } | { kind: "checkout"; root: string; ancestors?: WorkspaceAncestor[] };
export interface WorkspaceReaderInput { workdir: string; corridor: WorkspaceCorridor; groups: readonly WorkspaceFileGroup[]; limit: number }

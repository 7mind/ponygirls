import { statSync } from "node:fs";
import type { WorkspaceRead } from "./contract.ts";

export interface AccessDirectory { path: string; dev: string; ino: string; birth: string }
export function directoryIdentity(path: string): AccessDirectory {
  const st = statSync(path, { bigint: true });
  if (!st.isDirectory()) throw new Error("Expected a directory");
  return { path, dev: String(st.dev), ino: String(st.ino), birth: String(st.birthtimeNs) };
}
export interface WorkspaceAncestor { identity: AccessDirectory; paths: { path: string; scope: string }[] }
export type WorkspaceCorridor = { kind: "access"; directory: AccessDirectory } | { kind: "checkout"; root: string; ancestors?: WorkspaceAncestor[] };
export interface WorkspaceReaderInput extends WorkspaceRead { workdir: string; corridor: WorkspaceCorridor; limit: number }

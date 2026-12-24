import { lstatSync, realpathSync } from "node:fs";
import { basename, dirname, join } from "node:path";
import type { ExtensionContext, SessionStartEvent } from "@earendil-works/pi-coding-agent";
import { ROOM_PATTERN } from "./framing.ts";

/** A worktree has a .git file, a regular checkout has a directory. No Git command or project configuration is executed. */
export function projectRoot(cwd: string): string {
  const directory = realpathSync(cwd);
  for (let candidate = directory; ; candidate = dirname(candidate)) {
    const marker = lstatSync(join(candidate, ".git"), { throwIfNoEntry: false });
    if (marker !== undefined) {
      if (marker.isFile() || marker.isDirectory()) return candidate;
      throw new Error("Blabber cannot identify the project root");
    }
    if (dirname(candidate) === candidate) return directory;
  }
}

export function autoJoinRoom(owner: string, root: string): string | null {
  const project = basename(root).toLowerCase();
  const room = `${owner}-${project}`;
  return ROOM_PATTERN.test(owner) && ROOM_PATTERN.test(project) && ROOM_PATTERN.test(room) ? room : null;
}

/** `startup` also covers --session/--continue; a fresh Pi journal's reserved path does not exist until the first conversation. */
export function canAutoJoin(context: ExtensionContext, reason: SessionStartEvent["reason"]): boolean {
  if ((reason !== "new" && reason !== "startup") || context.mode !== "tui" || !context.hasUI || !context.isProjectTrusted()) return false;
  const session = context.sessionManager;
  if (session.getHeader()?.parentSession !== undefined) return false;
  if (session.getEntries().some((entry) => entry.type === "message" || entry.type === "custom_message" || entry.type === "compaction" || entry.type === "branch_summary")) return false;
  const file = session.getSessionFile();
  return file === undefined || lstatSync(file, { throwIfNoEntry: false }) === undefined;
}

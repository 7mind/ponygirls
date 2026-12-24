import { Change_Answer, Change_Dismiss, Change_Done, Change_FollowUp } from "@ponygirls/reins-api/reins/api/Change.js";
import { type Command, Command_Prompt, Command_Rename, Command_UpdateItem } from "@ponygirls/reins-api/reins/api/Command.js";
import { type Result, Result_Renamed, Result_Saved, Result_Submitted } from "@ponygirls/reins-api/reins/api/Result.js";

export const ACTIVITY_ENTRY = "ponygirls.reins.remote";
export type RemoteAction = { at: string } & (
  | { kind: "prompt"; id: null; busy: boolean }
  | { kind: "rename"; id: null }
  | { kind: "answer" | "dismiss" | "done" | "follow-up" | "viewed"; id: string }
);

export function completed(command: Command | null, result: Result, at: string): RemoteAction | null {
  if (command instanceof Command_Prompt && result instanceof Result_Submitted) return { kind: "prompt", at, id: null, busy: result.busy };
  if (command instanceof Command_Rename && result instanceof Result_Renamed) return { kind: "rename", at, id: null };
  if (!(command instanceof Command_UpdateItem) || !(result instanceof Result_Saved)) return null;
  const { change } = command;
  const kind = change instanceof Change_Answer ? "answer" : change instanceof Change_Done ? "done" :
    change instanceof Change_Dismiss ? "dismiss" : change instanceof Change_FollowUp ? "follow-up" : "viewed";
  return { kind, id: result.id, at };
}

/** A session journal may have been imported. Never render arbitrary stored text. */
export function readAction(value: unknown, sessionId: string): RemoteAction | null {
  if (!value || typeof value !== "object" || !("sessionId" in value) || value.sessionId !== sessionId ||
    !("version" in value) || value.version !== 1 || !("at" in value) || typeof value.at !== "string" ||
    !Number.isFinite(Date.parse(value.at)) || !("kind" in value) || !("id" in value)) return null;
  const at = new Date(value.at).toISOString();
  const { kind, id } = value;
  if (kind === "prompt" && id === null && "busy" in value && typeof value.busy === "boolean") return { kind, at, id, busy: value.busy };
  if (kind === "rename" && id === null) return { kind, at, id };
  if (typeof id !== "string" || !/^(?:Q|OA|A)[1-9]\d{0,15}$/.test(id)) return null;
  if (kind === "answer" || kind === "done" || kind === "dismiss" || kind === "follow-up" || kind === "viewed") return { kind, at, id };
  return null;
}

export function actionLabel(action: RemoteAction): string {
  if (action.kind === "rename") return "session renamed";
  return action.kind === "prompt" ? action.busy ? "prompt submitted as a follow-up" : "prompt submitted" : `${action.kind} ${action.id}`;
}

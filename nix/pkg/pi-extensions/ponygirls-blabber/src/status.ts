/** The plain-text report of `/blabber` without arguments. State first, provenance last. */
import { CLIENT_CODE } from "./client.ts";
import { safeHandle } from "./framing.ts";
import { describeAgent, unreportedText, type SelfIdentity } from "./identity.ts";
import { WAKE_BUDGET, type WakeMode } from "./policy.ts";
import type { ConnectionState, PollFailure } from "./poller.ts";
import type { Connection, SettingsResolution } from "./settings.ts";
import { configurationHelp } from "./settings.ts";
import type { AcceptMode, BlabberState } from "./state.ts";

export const WAKE_TEXT: Readonly<Record<WakeMode, string>> = {
  dm: "direct messages may start or continue a run; room messages wait for the next turn",
  all: "room and direct messages may start or continue a run",
  off: "no message starts or continues a run; all wait for the next turn",
};
export const ACCEPT_TEXT: Readonly<Record<AcceptMode, string>> = {
  room: "messages of every member of the room",
  own: "only messages of sessions of your own account",
};

export interface StatusInput {
  settings: SettingsResolution;
  defaultsPath: string;
  state: BlabberState;
  /** This session's handle in the room, when the server has reported it. */
  handle: string | null;
  /** The poller's view; null when no poller runs. */
  connection: ConnectionState | null;
  /** Why an enabled session has no poller. */
  halted: PollFailure | null;
  budget: number;
  abortHold: boolean;
  /** The own user's chat message that last restored the wake budget; null when the user's input did since. */
  budgetRestoredBy: number | null;
  delivered: number;
  /** What this session reports about itself, as it is sent at attach. */
  identity: SelfIdentity;
  /** Why the room still has an older identification. */
  identityFailure: PollFailure | null;
  /** A disable that the session journal refused: the saved session still says enabled. */
  unsavedDisable: boolean;
}

/** `code: detail`, or `code (reason): detail` when the server gave a reason (ruling R27). */
export function failureText(failure: PollFailure): string {
  return `${failure.code}${failure.reason === null ? "" : ` (${failure.reason})`}: ${failure.detail}`;
}

function connectionText(input: StatusInput): string {
  if (input.halted !== null) return `not connected (${failureText(input.halted)})`;
  const connection = input.connection;
  if (connection === null) return "not connected";
  switch (connection.kind) {
    case "connected": return "connected";
    case "connecting": return "connecting";
    case "retrying": return `retrying since ${new Date(connection.since).toISOString().replace(/\.\d{3}Z$/, "Z")} (${failureText(connection.failure)})`;
    case "stopped":
      if (connection.failure.code === "unauthorized") return `unauthorized (${connection.failure.detail}); polling stopped`;
      if (connection.failure.code === CLIENT_CODE.versionMismatch) return `incompatible server (${connection.failure.detail}); polling stopped`;
      if (connection.failure.code === "forbidden") return `refused (${connection.failure.detail}): this session was removed from the room, or the room was archived; polling stopped`;
      return `stopped (${failureText(connection.failure)})`;
  }
}

function settingsText(connection: Connection, defaultsPath: string): string {
  const token = connection.credential.kind === "literal" ? "token from BLABBER_TOKEN" : `token file ${connection.credential.path}`;
  return `Server: ${connection.endpoint} (${token}; defaults file ${defaultsPath})`;
}

export function statusText(input: StatusInput): string {
  const { settings, state } = input;
  if (settings.kind === "unconfigured") {
    const help = configurationHelp(input.defaultsPath);
    return state.enabled && state.room !== null ? `This session is enabled for room ${state.room}, but nothing is polled.\n${help}` : help;
  }
  const lines: string[] = [];
  if (state.enabled && state.room !== null) {
    lines.push(`Blabber: enabled · room ${state.room} · ${input.handle === null ? `nick ${String(state.nick)}` : safeHandle(input.handle)}`);
    lines.push(`Connection: ${connectionText(input)}`);
  } else {
    lines.push("Blabber: disabled in this session. /blabber enable <room> joins a room.");
    if (input.unsavedDisable) lines.push("Not saved: the session journal still says enabled and the session will attach again when it is reopened; run /blabber disable again.");
  }
  const hold = input.abortHold ? "; held until then (a run was aborted, or this session was continued without proof of a clean stop)" : "";
  lines.push(`Wake: ${state.wake} (${WAKE_TEXT[state.wake]})`);
  if (state.enabled || input.abortHold || input.budget !== WAKE_BUDGET) lines.push(`Wake budget: ${input.budget} of ${WAKE_BUDGET} left until your next prompt${hold}`);
  if (input.budgetRestoredBy !== null) {
    lines.push(`Last restored by your message #${input.budgetRestoredBy} in the chat room; your next prompt in this terminal restores it as well${input.abortHold ? ", and only that lifts the hold" : ""}`);
  }
  lines.push(`Accept: ${state.accept} (${ACCEPT_TEXT[state.accept]})`);
  lines.push(`Identifies as: ${describeAgent(input.identity.agent, true)} (self-reported to the room, not verified by the server)`);
  if (input.identity.unreported.length > 0) lines.push(`Not reported: ${unreportedText(input.identity.unreported)}`);
  if (input.identityFailure !== null) lines.push(`The room has an older identification: the change could not be sent (${failureText(input.identityFailure)})`);
  lines.push(input.delivered === 0 ? "Delivered: no messages in this session" : `Delivered: ${input.delivered} ${input.delivered === 1 ? "message" : "messages"} in this session`);
  lines.push(settings.kind === "ready"
    ? settingsText(settings.connection, input.defaultsPath)
    : `Settings: invalid (${settings.code}: ${settings.detail}); fix ${input.defaultsPath} or the BLABBER_* variables`);
  return lines.join("\n");
}

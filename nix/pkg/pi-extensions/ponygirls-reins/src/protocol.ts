import { decodeUeba, encodeUeba } from "@ponygirls/reins-api/BaboonSharedRuntime.js";
import { Change_Answer, Change_Dismiss, Change_Done, Change_FollowUp, Change_Viewed } from "@ponygirls/reins-api/reins/api/Change.js";
import { ClientFrame, type ClientFrame_Finish, type ClientFrame_Publish, type ClientFrame_Transcript } from "@ponygirls/reins-api/reins/api/ClientFrame.js";
import { type Command, Command_ListInbox, Command_Prompt, Command_ReadItem, Command_Rename, Command_UpdateItem } from "@ponygirls/reins-api/reins/api/Command.js";
import { ServerFrame, ServerFrame_Dispatch } from "@ponygirls/reins-api/reins/api/ServerFrame.js";
import { INBOX_LIMITS, parseItemId } from "../../ponygirls-inbox/src/store.ts";

export const PROTOCOL = `reins.ueba.${ServerFrame.BaboonDomainVersion}`;
export const MAX_FRAME_BYTES = 1024 * 1024;
export const MAX_I32 = 0x7fff_ffff;
const MAX_PROMPT = 16_000;
/** A session's name, in UTF-16 units: what the server takes of it in a roster. */
export const MAX_NAME = 256;

function text(value: unknown, limit: number): value is string {
  return typeof value === "string" && value.length <= limit && value.trim() !== "" && !value.includes("\0") && value.isWellFormed();
}

function offset(value: number): boolean {
  return Number.isInteger(value) && value >= 0 && value <= MAX_I32;
}

function valid(command: Command): boolean {
  if (command instanceof Command_Prompt) {
    return text(command.text, MAX_PROMPT) && !/^[\s]*[!/]|[\x00-\x08\x0b\x0c\x0e-\x1f\x7f-\x9f]/u.test(command.text);
  }
  if (command instanceof Command_ListInbox) return typeof command.pendingOnly === "boolean" && offset(command.offset);
  // A name is one line. The empty one takes the session's name away.
  if (command instanceof Command_Rename) {
    return typeof command.name === "string" && command.name.length <= MAX_NAME && command.name.isWellFormed() && !/[\x00-\x1f\x7f-\x9f\u2028\u2029]/.test(command.name);
  }
  parseItemId(command.id);
  if (command instanceof Command_ReadItem) return offset(command.activityOffset);
  if (!(command instanceof Command_UpdateItem) || !Number.isInteger(command.revision) || command.revision < 1 || command.revision >= MAX_I32) return false;
  const { change } = command;
  if (change instanceof Change_Answer) return text(change.text, INBOX_LIMITS.answer);
  if (change instanceof Change_FollowUp) return text(change.text, INBOX_LIMITS.comment);
  if (change instanceof Change_Done || change instanceof Change_Dismiss) return change.note === undefined || text(change.note, INBOX_LIMITS.note);
  return change instanceof Change_Viewed;
}

export interface Dispatch { readonly ticket: string; readonly command: Command | null }

/** An invalid command consumes its ticket. A bad envelope or replay retires the link. */
export function dispatch(frame: Uint8Array, lastTicket: string): Dispatch {
  if (frame.byteLength > MAX_FRAME_BYTES) throw new Error("Oversized frame");
  const decoded = decodeUeba(ServerFrame.binCodec(), frame);
  if (!(decoded instanceof ServerFrame_Dispatch)) throw new Error("Expected Dispatch");
  const { ticket, command } = decoded;
  if (!/^[1-9]\d*$/.test(ticket) || ticket.length < lastTicket.length ||
    (ticket.length === lastTicket.length && ticket <= lastTicket)) throw new Error("Invalid ticket");
  try {
    if (valid(command)) return { ticket, command };
  } catch { /* Invalid command, not a local exception to disclose. */ }
  return { ticket, command: null };
}

// UTF-8 permits NUL, but Reins does not, even in nested inbox fields.
function checkText(value: unknown): void {
  if (typeof value === "string" && value.includes("\0")) throw new Error("Invalid Reins text");
  if (value !== null && typeof value === "object") Object.values(value).forEach(checkText);
}

export function encode(frame: ClientFrame_Publish | ClientFrame_Finish | ClientFrame_Transcript): Uint8Array {
  checkText(frame);
  const body = encodeUeba(ClientFrame.binCodec(), frame);
  if (body.byteLength > MAX_FRAME_BYTES) throw new Error("Oversized frame");
  return body;
}

export function abbreviated(text: string, limit: number): string {
  if (text.length <= limit) return text;
  let end = limit - 1;
  if (/[\ud800-\udbff]/.test(text[end - 1])) end--;
  return text.slice(0, end) + "…";
}

/** The end of a text that is too long: of a directory, its last names say the most. */
export function ending(text: string, limit: number): string {
  if (text.length <= limit) return text;
  let start = text.length - (limit - 1);
  if (/[\udc00-\udfff]/.test(text[start])) start++;
  return "…" + text.slice(start);
}

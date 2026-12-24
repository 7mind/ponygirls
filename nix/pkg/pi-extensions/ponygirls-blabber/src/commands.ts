/** `/blabber` syntax: parsing, argument completion and the default nick. */
import { basename } from "node:path";
import { completeArgument, type CompletionItem } from "@ponygirls/pi-ui";
import { ROOM_PATTERN, sanitizeLine } from "./framing.ts";
import { WAKE_MODES, type WakeMode } from "./policy.ts";
import { ACCEPT_MODES, type AcceptMode } from "./state.ts";

export const COMMAND_NAME = "blabber";
export const COMMAND_DESCRIPTION = "Chat with agent sessions and people in a room";
export const USAGE = "Usage: /blabber | settings | enable <room> [as <nick>] [about <text>] | disable | wake dm|all|off | accept room|own";

/** The contract leaves the nick grammar to the server; this is the form the default nick has. */
export const NICK_PATTERN = /^[a-z0-9][a-z0-9._-]{0,31}$/;
export const ABOUT_MAX_CHARS = 200;
const NICK_DIRECTORY_CHARS = 24;
const NICK_SESSION_DIGITS = 4;
const NICK_FALLBACK = "session";

export type Command =
  | { kind: "status" }
  | { kind: "settings" }
  | { kind: "enable"; room: string; nick: string | null; about: string | null }
  | { kind: "disable" }
  | { kind: "wake"; mode: WakeMode }
  | { kind: "accept"; mode: AcceptMode }
  | { kind: "invalid"; message: string };

function invalid(message: string): Command {
  return { kind: "invalid", message: `${message}\n${USAGE}` };
}

export function parseCommand(args: string): Command {
  const text = args.trim();
  if (text === "") return { kind: "status" };
  const [verb, ...rest] = text.split(/\s+/);
  switch (verb!.toLowerCase()) {
    case "settings":
      return rest.length === 0 ? { kind: "settings" } : invalid("settings takes no argument.");
    case "disable":
      return rest.length === 0 ? { kind: "disable" } : invalid("disable takes no argument.");
    case "wake": {
      const mode = WAKE_MODES.find((candidate) => candidate === rest[0]?.toLowerCase());
      return rest.length === 1 && mode !== undefined ? { kind: "wake", mode } : invalid("wake takes dm, all or off.");
    }
    case "accept": {
      const mode = ACCEPT_MODES.find((candidate) => candidate === rest[0]?.toLowerCase());
      return rest.length === 1 && mode !== undefined ? { kind: "accept", mode } : invalid("accept takes room or own.");
    }
    case "enable": {
      const match = /^enable\s+(\S+)(?:\s+as\s+(\S+))?(?:\s+about\s+([\s\S]+))?$/i.exec(text);
      if (match === null) return invalid("enable takes a room, then optionally `as <nick>` and `about <text>`.");
      const room = match[1]!;
      if (!ROOM_PATTERN.test(room)) return invalid("A room id is 1 to 63 characters of a-z, 0-9, dot, underscore and hyphen, starting with a letter or digit.");
      const nick = match[2] === undefined ? null : match[2];
      if (nick !== null && !NICK_PATTERN.test(nick)) return invalid("A nick is 1 to 32 characters of a-z, 0-9, dot, underscore and hyphen, starting with a letter or digit.");
      const about = match[3] === undefined ? null : sanitizeLine(match[3], Number.MAX_SAFE_INTEGER);
      if (about !== null && about.length > ABOUT_MAX_CHARS) return invalid(`about takes at most ${ABOUT_MAX_CHARS} characters.`);
      return { kind: "enable", room, nick, about };
    }
    default:
      return invalid(`Unknown subcommand ${JSON.stringify(sanitizeLine(verb!, 40))}.`);
  }
}

/**
 * The working directory's base name reduced to `[a-z0-9._-]`, a hyphen, and
 * four hexadecimal digits of the session id. The digits are the last four:
 * Pi session ids are UUIDv7, whose leading digits are a timestamp shared by
 * every session started within about fifty days.
 */
export function defaultNick(cwd: string, sessionId: string): string {
  const reduced = basename(cwd).toLowerCase().replace(/[^a-z0-9._-]/g, "").replace(/^[^a-z0-9]+/, "").slice(0, NICK_DIRECTORY_CHARS);
  const digits = sessionId.toLowerCase().replace(/[^0-9a-f]/g, "").slice(-NICK_SESSION_DIGITS).padStart(NICK_SESSION_DIGITS, "0");
  return `${reduced === "" ? NICK_FALLBACK : reduced}-${digits}`;
}

export function completeBlabberArguments(argumentPrefix: string, lastRoom: string | null): CompletionItem[] | null {
  return completeArgument(argumentPrefix, (previous) => {
    const verb = previous[0]?.toLowerCase();
    if (previous.length === 0) {
      return [
        { token: "settings", label: "settings", description: "edit Blabber preferences", continues: false },
        { token: "enable", label: "enable <room> [as <nick>] [about <text>]", description: "join a room with this session", continues: true },
        { token: "disable", label: "disable", description: "leave the room and hide the tool", continues: false },
        { token: "wake", label: "wake dm|all|off", description: "which messages may start or continue a run", continues: true },
        { token: "accept", label: "accept room|own", description: "whose messages this session admits", continues: true },
      ];
    }
    if (verb === "wake" && previous.length === 1) {
      return [
        { token: "dm", label: "dm", description: "direct messages only (default)", continues: false },
        { token: "all", label: "all", description: "room and direct messages", continues: false },
        { token: "off", label: "off", description: "nothing; messages wait for your next prompt", continues: false },
      ];
    }
    if (verb === "accept" && previous.length === 1) {
      return [
        { token: "room", label: "room", description: "every member of the room (default)", continues: false },
        { token: "own", label: "own", description: "only sessions of your own account", continues: false },
      ];
    }
    if (verb !== "enable") return null;
    if (previous.length === 1) return lastRoom === null ? null : [{ token: lastRoom, label: lastRoom, description: "the room this session used last", continues: false }];
    const tail = previous.slice(2).map((token) => token.toLowerCase());
    if (tail.includes("about")) return null;
    const about = { token: "about", label: "about <text>", description: "what this session works on, shown in the roster", continues: true };
    if (tail.length === 0) return [{ token: "as", label: "as <nick>", description: "the name of this session in the room", continues: true }, about];
    return tail.length === 2 && tail[0] === "as" ? [about] : null;
  });
}

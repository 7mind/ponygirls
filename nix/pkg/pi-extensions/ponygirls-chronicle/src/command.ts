/**
 * The `/chronicle` command's arguments: parsing and completion.
 *
 *   /chronicle            the status pane
 *   /chronicle status     the same
 *   /chronicle pause      hold uploads back; the collector keeps what is queued
 *   /chronicle resume     continue
 *   /chronicle exclude    stop collecting this project
 *   /chronicle include    collect it again
 */
import { completeArgument, type ArgumentChoice, type CompletionItem } from "@ponygirls/pi-ui";
import { COMMAND, type Control } from "./presentation.ts";

export type ChronicleCommand = { readonly kind: "status" } | { readonly kind: "control"; readonly control: Control };

const choice = (token: string, description: string): ArgumentChoice => ({ token, label: token, description, continues: false });
const CHOICES: readonly ArgumentChoice[] = [
  choice("status", "Open the collector's status"),
  choice("pause", "Hold uploads back; queued uploads are kept"),
  choice("resume", "Continue uploads"),
  choice("exclude", "Stop collecting this project"),
  choice("include", "Collect this project again"),
];
const CONTROLS: Readonly<Record<string, Control>> = { pause: "pause", resume: "resume", exclude: "exclude", include: "include" };

export const ARGUMENTS = `/${COMMAND} takes one of: ${CHOICES.map((item) => item.token).join(", ")}.`;

/** Null for arguments the command does not have. */
export function parseChronicleCommand(args: string): ChronicleCommand | null {
  const words = args.trim().split(/\s+/).filter((word) => word !== "");
  if (words.length === 0) return { kind: "status" };
  if (words.length > 1) return null;
  const word = words[0]!.toLowerCase();
  if (word === "status") return { kind: "status" };
  return Object.hasOwn(CONTROLS, word) ? { kind: "control", control: CONTROLS[word]! } : null;
}

export function completeChronicleArguments(prefix: string): CompletionItem[] | null {
  return completeArgument(prefix, (previous) => previous.length === 0 ? CHOICES : null);
}

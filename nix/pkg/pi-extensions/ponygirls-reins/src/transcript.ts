import type { SessionEntry } from "@earendil-works/pi-coding-agent";
import { JournalTail, type JournalSource } from "@ponygirls/pi-settings";
import { Entry } from "@ponygirls/reins-api/reins/api/Entry.js";
import { EntryKind } from "@ponygirls/reins-api/reins/api/EntryKind.js";
import { abbreviated } from "./protocol.ts";

/** Sizes are UTF-16 units, as the server counts them. `entries` and `size` bound the tail the server keeps;
 * `text` is the server's limit for one entry, `aside` this bridge's own for what is read in passing.
 * A whole tail travels in one frame, so that a receiver never holds half of one: cleaned text takes at most three
 * bytes a unit on the wire, which keeps `size` units with their entries below the frame limit of 1 MiB. */
export const LIMITS = Object.freeze({ entries: 200, size: 256 * 1024, text: 8000, aside: 2000, value: 500, label: 128, title: 160 });

/** The part of pi's session manager a transcript reader uses, for one journal. Neither call copies the journal. */
export interface Branch {
  getLeafId(): string | null;
  getEntry(id: string): SessionEntry | undefined;
}

/** What a receiver that holds the earlier steps needs next: `reset` replaces what it holds, otherwise it extends it.
 * A step holds no more than a tail. */
export interface Step { readonly reset: boolean; readonly entries: readonly Entry[] }
export interface Tail { poll(): Step | null }

function record(value: unknown): value is Record<string, unknown> {
  return value !== null && typeof value === "object" && !Array.isArray(value);
}

// CSI sequences, OSC sequences of a plausible length, and the shorter escapes; then every other control
// character but tab and line feed.
const ESCAPES = /\x1b(?:\[[0-?]*[ -/]*[@-~]|\][^\x07\x1b]{0,256}(?:\x07|\x1b\\)?|[ -/]+[0-~]|[@-Z\\-_])/g;
const CONTROLS = /[\x00-\x08\x0b-\x1f\x7f-\x9f]/g;

/** Text as a browser can show it and the wire can carry it: tool output holds terminal escapes, NULs and halves of surrogate pairs. */
function clean(text: string): string {
  // Well formed again at the end: an escape of bounded length can end between the halves of a surrogate pair.
  return text.toWellFormed().replace(/\r\n?/g, "\n").replace(ESCAPES, "").replace(CONTROLS, "").toWellFormed();
}

/** A text on one line, as a list shows it: nothing a terminal wrote for itself, every run of white space one space. */
export function oneLine(text: string): string {
  return clean(text).replace(/\s+/g, " ").trim();
}

/** A name or a path on one line, otherwise as it is written: a line break or a tab in it becomes a space, and the
 * spaces it has stay, so that two names or directories that differ are not shown as one. */
export function plainLine(text: string): string {
  return clean(text).replace(/[\t\n\u2028\u2029]/g, " ");
}

/** A time as the wire carries it, or undefined for what is no time. */
export function instant(value: unknown): string | undefined {
  const time = typeof value === "string" ? Date.parse(value) : NaN;
  return Number.isFinite(time) ? new Date(time).toISOString() : undefined;
}

/** The beginning and the end of a long text: an answer's conclusion and a command's error are at the end. */
function shortened(text: string, limit: number): { text: string; cut: boolean } {
  if (text.length <= limit) return { text, cut: false };
  const mark = (omitted: number) => `\n… ${omitted} characters omitted …\n`;
  const room = limit - mark(text.length).length;
  let head = Math.ceil(room * 2 / 3), tail = room - head;
  if (/[\ud800-\udbff]/.test(text[head - 1])) head--;
  if (/[\udc00-\udfff]/.test(text[text.length - tail])) tail--;
  return { text: text.slice(0, head) + mark(text.length - head - tail) + text.slice(text.length - tail), cut: true };
}

/** Without leading blank lines and trailing space, which carry nothing; the indentation of the first line may.
 * Not a pattern: one that repeats a group for every blank line exhausts the engine's stack on megabytes of them. */
function unpadded(text: string): string {
  let start = 0;
  for (let i = 0; i < text.length; i++) {
    const unit = text.charCodeAt(i);
    if (unit === 10) start = i + 1;
    else if (unit !== 32 && unit !== 9) break;
  }
  return text.slice(start).trimEnd();
}

function line(at: string, kind: EntryKind, label: string, raw: string, limit: number, failed = false): Entry {
  const { text, cut } = shortened(unpadded(clean(raw)), limit);
  return new Entry(at, kind, abbreviated(oneLine(label), LIMITS.label), text, cut, failed);
}

function plain(content: unknown): string {
  if (typeof content === "string") return content;
  if (!Array.isArray(content)) return "";
  return content.map(block => !record(block) ? "" : block.type === "text" && typeof block.text === "string" ? block.text
    : block.type === "image" ? "[image]" : "").filter(text => text !== "").join("\n");
}

function described(args: unknown): string {
  const json = (value: unknown): string => { try { return JSON.stringify(value) ?? ""; } catch { return ""; } };
  if (!record(args)) return json(args);
  return Object.entries(args).map(([key, value]) =>
    `${key}: ${shortened(clean(typeof value === "string" ? value : json(value)), LIMITS.value).text}`).join("\n");
}

function message(at: string, value: unknown): Entry[] {
  if (!record(value)) return [];
  switch (value.role) {
    case "user": {
      const text = plain(value.content);
      return text.trim() === "" ? [] : [line(at, EntryKind.User, "", text, LIMITS.text)];
    }
    case "assistant": {
      const out: Entry[] = [];
      for (const block of Array.isArray(value.content) ? value.content : []) {
        if (!record(block)) continue;
        if (block.type === "thinking" && typeof block.thinking === "string" && block.thinking.trim() !== "") out.push(line(at, EntryKind.Thinking, "", block.thinking, LIMITS.aside));
        else if (block.type === "text" && typeof block.text === "string" && block.text.trim() !== "") out.push(line(at, EntryKind.Assistant, "", block.text, LIMITS.text));
        else if (block.type === "toolCall" && typeof block.name === "string") out.push(line(at, EntryKind.Call, block.name, described(block.arguments), LIMITS.aside));
      }
      if (value.stopReason === "error" || value.stopReason === "aborted") {
        out.push(line(at, EntryKind.Note, value.stopReason, typeof value.errorMessage === "string" ? value.errorMessage : "", LIMITS.aside, true));
      }
      return out;
    }
    case "toolResult":
      return [line(at, EntryKind.Output, typeof value.toolName === "string" ? value.toolName : "", plain(value.content), LIMITS.aside, value.isError === true)];
    case "bashExecution": {
      const failed = value.cancelled === true || (typeof value.exitCode === "number" && value.exitCode !== 0);
      return [line(at, EntryKind.Call, "!", typeof value.command === "string" ? value.command : "", LIMITS.aside),
        line(at, EntryKind.Output, "!", typeof value.output === "string" ? value.output : "", LIMITS.aside, failed)];
    }
    case "custom":
      return value.display === true ? [line(at, EntryKind.Note, typeof value.customType === "string" ? value.customType : "", plain(value.content), LIMITS.aside)] : [];
    // The system prompt and tool declarations never leave the host; neither does a role this bridge does not know.
    default: return [];
  }
}

/** What one journal entry shows of the conversation, oldest first: nothing for pi's and extensions' bookkeeping,
 * for the system prompt, and for what pi itself hides. The journal may have been imported, so shapes are checked. */
export function lines(entry: SessionEntry): Entry[] {
  const source: Record<string, unknown> = { ...entry };
  const at = instant(source.timestamp) ?? "";
  const text = (value: unknown) => typeof value === "string" ? value : "";
  switch (source.type) {
    case "message": return message(at, source.message);
    case "custom_message": return source.display === true ? [line(at, EntryKind.Note, text(source.customType), plain(source.content), LIMITS.aside)] : [];
    case "compaction": return [line(at, EntryKind.Note, "compaction", text(source.summary), LIMITS.aside)];
    case "branch_summary": return [line(at, EntryKind.Note, "branch summary", text(source.summary), LIMITS.aside)];
    default: return [];
  }
}

function weight(entry: Entry): number { return entry.text.length + entry.label.length + entry.at.length; }

/** Who spoke in a journal entry, if it is a prompt or a reply, and the message that says what. */
function spoken(entry: SessionEntry): { readonly role: "user" | "assistant"; readonly message: Record<string, unknown> } | null {
  const source: Record<string, unknown> = { ...entry };
  const message = source.type === "message" && record(source.message) ? source.message : null;
  return message !== null && (message.role === "user" || message.role === "assistant") ? { role: message.role, message } : null;
}

/** The beginning of a session's first prompt on one line: what pi's own list of sessions calls a session that has
 * no name. As there, a prompt is its text; one that is only an image is not the first. The journal is read once,
 * then only what was added to it, until a prompt is found: a session's first prompt never becomes another one,
 * also when nothing of it is left to show. */
export class FirstPrompt {
  private readonly journal = new JournalTail();
  private found: string | null = null;

  read(source: JournalSource): string {
    if (this.found !== null) return this.found;
    for (const entry of this.journal.advance(source).entries) {
      const said = spoken(entry);
      if (said === null || said.role !== "user") continue;
      const content = said.message.content;
      const text = typeof content === "string" ? content : !Array.isArray(content) ? ""
        : content.flatMap(block => record(block) && block.type === "text" && typeof block.text === "string" ? [block.text] : []).join(" ");
      if (text === "") continue;
      // Only its beginning is shown; a prompt of megabytes is not cleaned to find it.
      this.found = abbreviated(oneLine(text.trimStart().slice(0, LIMITS.title * 16)), LIMITS.title);
      return this.found;
    }
    return "";
  }
}

/** That someone spoke in a session, and when: `at` is absent where its journal does not tell the time. */
export interface Spoken { readonly at: string | undefined }
const UNTOLD: Spoken = { at: undefined };

/** The newest prompt or reply on the session's branch; `null` where the branch was read to its root and nobody
 * has spoken. As pi, a branch ends at an entry without a parent, whatever a journal uses for ids, and a message's
 * own time comes before its entry's; a time that is none is no time. An imported journal can name an entry as its
 * own ancestor, or one it does not hold: of such a branch nothing is told. */
export function lastSpoken(branch: Branch): Spoken | null {
  const passed = new Set<string>();
  for (let id = branch.getLeafId(); id;) {
    if (passed.has(id)) return UNTOLD;
    passed.add(id);
    const entry = branch.getEntry(id);
    if (entry === undefined) return UNTOLD;
    const said = spoken(entry);
    if (said !== null) {
      const own = said.message.timestamp, time = typeof own === "number" ? new Date(own).getTime() : NaN;
      return { at: Number.isNaN(time) ? instant(entry.timestamp) : new Date(time).toISOString() };
    }
    id = entry.parentId;
  }
  return null;
}

/** One reader's view of a session's branch: the newest entries first, then only what was added since.
 * Entries never change and keep their parents, so the leaf alone says what the branch is, and reaching the leaf
 * of the previous poll on the way to the root proves that everything before it was sent. Any other move of the
 * leaf (navigation in the tree) starts over. */
export class TranscriptFeed implements Tail {
  private readonly branch: Branch;
  /** The leaf of the branch that was sent (`null`: an empty branch), once something was. */
  private sent: { readonly leaf: string | null } | null = null;

  constructor(branch: Branch) { this.branch = branch; }

  poll(): Step | null {
    const leaf = this.branch.getLeafId(), sent = this.sent;
    const newest: Entry[] = [];
    let size = 0, reset = true;
    walk: for (let id = leaf;;) {
      // Also at the root: a branch that grew from nothing extends the empty tail that was sent.
      if (sent !== null && id === sent.leaf) { reset = false; break; }
      const entry = id === null ? undefined : this.branch.getEntry(id);
      if (entry === undefined) break;
      for (const shown of lines(entry).reverse()) {
        // The receiver keeps this many of the newest: older ones would be dropped on arrival.
        if (newest.length >= LIMITS.entries || size + weight(shown) > LIMITS.size) break walk;
        newest.push(shown);
        size += weight(shown);
      }
      id = entry.parentId;
    }
    this.sent = { leaf };
    return reset || newest.length > 0 ? { reset, entries: newest.reverse() } : null;
  }
}

/**
 * The safe Markdown subset of message text (choice 9): paragraphs, emphasis, inline code, fenced code blocks with a
 * language label, lists, and links shown with their address after the link text. It produces data, never markup: the
 * views render it as React elements, so no part of a body becomes HTML, and only `http` and `https` addresses become
 * links. Adapted from Chronicle's transcript formatter (`chronicle/web/src/message-format.ts`).
 */

export type MessageBlock = { kind: "text"; text: string } | { kind: "code"; text: string; language: string };
export type InlinePart =
  | { kind: "text" | "strong" | "emphasis" | "code"; text: string }
  | { kind: "link"; text: string; href: string; bare: boolean };
export type TextBlock =
  | { kind: "paragraph"; lines: string[] }
  | { kind: "list"; ordered: boolean; start: number; items: string[] };

/** The body split into fenced code blocks and the text between them; an unclosed fence is text. */
export function messageBlocks(text: string): MessageBlock[] {
  const blocks: MessageBlock[] = [], lines = text.split("\n");
  let offset = 0, pending = 0;
  for (let index = 0; index < lines.length; index++) {
    const line = lines[index]!, start = offset;
    offset += line.length + (index < lines.length - 1 ? 1 : 0);
    const opening = /^ {0,3}(`{3,}|~{3,})(.*)$/.exec(line.replace(/\r$/, ""));
    if (opening === null || index === lines.length - 1) continue;
    const fence = opening[1]!, language = opening[2]!.trim();
    if (fence[0] === "`" && language.includes("`")) continue;
    const contentStart = offset;
    let closed = false;
    for (let next = index + 1; next < lines.length; next++) {
      const candidate = lines[next]!, closing = /^ {0,3}([`~]+)[ \t]*$/.exec(candidate.replace(/\r$/, ""));
      const contentEnd = offset;
      offset += candidate.length + (next < lines.length - 1 ? 1 : 0);
      if (closing === null || closing[1]!.length < fence.length || [...closing[1]!].some((char) => char !== fence[0])) continue;
      if (start > pending) blocks.push({ kind: "text", text: text.slice(pending, start) });
      blocks.push({ kind: "code", text: text.slice(contentStart, Math.max(contentStart, contentEnd - 1)), language });
      pending = offset; index = next; closed = true; break;
    }
    if (!closed) break;
  }
  if (pending < text.length || blocks.length === 0) blocks.push({ kind: "text", text: text.slice(pending) });
  return blocks;
}

const LIST_ITEM = /^[ \t]*([-+*]|\d{1,9}\.)[ \t]+(.*)$/;

/** Text between code blocks: paragraphs (separated by blank lines, their line breaks kept) and lists. */
export function textBlocks(text: string): TextBlock[] {
  const blocks: TextBlock[] = [];
  let paragraph: string[] = [];
  const flush = () => { if (paragraph.length > 0) blocks.push({ kind: "paragraph", lines: paragraph }); paragraph = []; };
  const lines = text.replace(/\r\n?/g, "\n").split("\n");
  for (let index = 0; index < lines.length; index++) {
    const line = lines[index]!;
    const item = LIST_ITEM.exec(line);
    if (item !== null) {
      flush();
      const ordered = /\d/.test(item[1]![0]!);
      const items: string[] = [];
      const start = ordered ? Number.parseInt(item[1]!, 10) : 1;
      let current: RegExpExecArray | null = item;
      while (current !== null && /\d/.test(current[1]![0]!) === ordered) {
        items.push(current[2]!);
        index++;
        current = index < lines.length ? LIST_ITEM.exec(lines[index]!) : null;
      }
      index--;
      blocks.push({ kind: "list", ordered, start, items });
    } else if (line.trim() === "") flush();
    else paragraph.push(line);
  }
  flush();
  return blocks;
}

function delimiterParts(text: string, mode: "code" | "emphasis"): InlinePart[] {
  const parts: InlinePart[] = [], tokens = [...text.matchAll(mode === "code" ? /`+|\n/g : /\*+|\n/g)];
  const closers = new Map<string, number>(), nextClosing = new Map<number, number>();
  for (let index = tokens.length - 1; index >= 0; index--) {
    const token = tokens[index]!, delimiter = token[0], start = token.index;
    if (delimiter === "\n") { closers.clear(); continue; }
    if (text[start - 1] === "\\") continue;
    const next = closers.get(delimiter);
    if (next !== undefined) nextClosing.set(index, next);
    if (delimiter[0] === "`" || (delimiter.length <= 2 && start > 0 && !/\s/.test(text[start - 1]!) && !/[\p{L}\p{N}_]/u.test(text[start + delimiter.length] ?? ""))) closers.set(delimiter, index);
  }
  let offset = 0;
  for (let index = 0; index < tokens.length; index++) {
    const token = tokens[index]!, delimiter = token[0], start = token.index, closingIndex = nextClosing.get(index);
    if (delimiter === "\n" || closingIndex === undefined || text[start - 1] === "\\") continue;
    if (delimiter[0] === "*" && (delimiter.length > 2 || /\s/.test(text[start + delimiter.length] ?? "") || /[\p{L}\p{N}_]/u.test(text[start - 1] ?? ""))) continue;
    const closing = tokens[closingIndex]!;
    if (start > offset) parts.push({ kind: "text", text: text.slice(offset, start) });
    parts.push({ kind: delimiter[0] === "`" ? "code" : delimiter.length === 2 ? "strong" : "emphasis", text: text.slice(start + delimiter.length, closing.index) });
    offset = closing.index + delimiter.length; index = closingIndex;
  }
  if (offset < text.length || parts.length === 0) parts.push({ kind: "text", text: text.slice(offset) });
  return parts;
}

/** `[label](address)` and bare addresses, `http` and `https` only; a trailing punctuation mark ends a bare address. */
const LINK = /\[([^\]\n]+)\]\((https?:\/\/[^\s)]+)\)|(https?:\/\/[^\s<>()]*[^\s<>().,;:!?'"])/g;

function linkParts(text: string): InlinePart[] {
  const parts: InlinePart[] = [];
  let offset = 0;
  for (const match of text.matchAll(LINK)) {
    const address = match[2] ?? match[3]!;
    let href: string;
    try { href = new URL(address).href; } catch { continue; }
    if (match.index > offset) parts.push({ kind: "text", text: text.slice(offset, match.index) });
    parts.push(match[1] === undefined ? { kind: "link", text: address, href, bare: true } : { kind: "link", text: match[1], href, bare: false });
    offset = match.index + match[0].length;
  }
  if (offset < text.length || parts.length === 0) parts.push({ kind: "text", text: text.slice(offset) });
  return parts;
}

/** Inline formatting of a line: code spans are opaque, links come before emphasis. */
export function inlineParts(text: string): InlinePart[] {
  return delimiterParts(text, "code").flatMap((part) => part.kind !== "text" ? [part]
    : linkParts(part.text).flatMap((inner) => inner.kind === "text" ? delimiterParts(inner.text, "emphasis") : [inner]));
}

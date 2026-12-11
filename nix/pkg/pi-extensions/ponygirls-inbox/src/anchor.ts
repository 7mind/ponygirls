/** Where in a session's chat a question was asked, read from the entries of its branch. */

/** The part of a session entry this module reads. */
export interface BranchEntry {
  id: string;
  type: string;
  message?: { role: string; content?: unknown };
}

/** Characters of the assistant's text before a question that an answer keeps; the end is kept, as it leads to the question. */
export const EXCERPT_LIMIT = 1_500;

/** The prefix of the user message that /question sends for the answer entry `id`. */
export const questionPrefix = (id: string): string => `Inbox question ${id}:`;

/** The text parts of a message's content: a string, or text parts among tool calls, thinking and images. */
export function messageText(content: unknown): string {
  if (typeof content === "string") return content;
  if (!Array.isArray(content)) return "";
  return content.flatMap((part: unknown) => {
    if (typeof part !== "object" || part === null) return [];
    const { type, text } = part as { type?: unknown; text?: unknown };
    return type === "text" && typeof text === "string" ? [text] : [];
  }).join("\n");
}

const normalized = (text: string): string => text.replace(/\s+/g, " ").trim().toLowerCase();

/** The text of the last assistant message with text before `end` (exclusive), cut to its last EXCERPT_LIMIT characters. */
export function assistantTextBefore(branch: readonly BranchEntry[], end: number): string {
  for (let i = Math.min(end, branch.length) - 1; i >= 0; i--) {
    const message = branch[i]!.message;
    if (branch[i]!.type !== "message" || message?.role !== "assistant") continue;
    const text = messageText(message.content).trim();
    if (text === "") continue;
    return text.length > EXCERPT_LIMIT ? `…${text.slice(text.length - EXCERPT_LIMIT + 1)}` : text;
  }
  return "";
}

/**
 * The user message that asked a question: the latest one that starts with the /question prefix of `id`, or,
 * without an id, the latest one that holds the question's text (whitespace and case aside). `entryId` is null
 * when no user message matches; `index` is where the assistant's text before it is looked for.
 */
export function locateQuestion(branch: readonly BranchEntry[], target: { id: string } | { question: string }): { entryId: string | null; index: number } {
  const matches = "id" in target
    ? (text: string) => text.trimStart().startsWith(questionPrefix(target.id))
    : (needle => (text: string) => needle !== "" && normalized(text).includes(needle))(normalized(target.question));
  for (let i = branch.length - 1; i >= 0; i--) {
    const entry = branch[i]!;
    if (entry.type === "message" && entry.message?.role === "user" && matches(messageText(entry.message.content))) return { entryId: entry.id, index: i };
  }
  return { entryId: null, index: branch.length };
}

/** /inbox argument completion: the verbs and the item ids each verb applies to. */
import { completeArgument, type ArgumentChoice, type CompletionItem } from "@ponygirls/pi-ui";
import { isOpen, type InboxItem } from "./store.ts";
import { title } from "./texts.ts";

const TITLE_LIMIT = 80;

const VERBS: readonly { verb: string; label: string; description: string; continues: boolean; applies: (item: InboxItem) => boolean }[] = [
  { verb: "answer", label: "answer Qn text", description: "save an answer to a question", continues: true, applies: (item) => item.kind === "question" && isOpen(item.status) },
  { verb: "done", label: "done OAn [note]", description: "report an operator action as done", continues: true, applies: (item) => item.kind === "action" && isOpen(item.status) },
  { verb: "dismiss", label: "dismiss Qn|OAn", description: "close an item without answering or doing it", continues: false, applies: (item) => item.kind !== "answer" && item.status !== "dismissed" },
  { verb: "reopen", label: "reopen Qn|OAn", description: "return a resolved item to the inbox", continues: false, applies: (item) => item.kind !== "answer" && !isOpen(item.status) },
  { verb: "follow-up", label: "follow-up Qn|OAn|An text", description: "add a follow-up without changing the item's status", continues: true, applies: () => true },
  { verb: "block", label: "block Qn|OAn reason", description: "mark an item blocked or update its blocker", continues: true, applies: (item) => isOpen(item.status) },
  { verb: "unblock", label: "unblock Qn|OAn", description: "clear a blocker and return an item to pending", continues: false, applies: (item) => item.status === "blocked" },
  { verb: "viewed", label: "viewed An", description: "mark an answer viewed", continues: false, applies: (item) => item.kind === "answer" && item.status !== "viewed" },
  { verb: "unread", label: "unread An", description: "mark an answer unread again", continues: false, applies: (item) => item.kind === "answer" && item.status === "viewed" && item.answer !== null },
];

/** Control characters are stripped by the caller-supplied `plain` before display. */
function itemChoice(item: InboxItem, continues: boolean, plain: (text: string) => string): ArgumentChoice {
  const text = title(item).replace(/\s+/g, " ");
  return {
    token: item.id,
    label: item.id,
    description: plain(`[${item.status}] ${text.length > TITLE_LIMIT ? `${text.slice(0, TITLE_LIMIT)}…` : text}`),
    continues,
  };
}

export function completeInboxArguments(argumentPrefix: string, items: readonly InboxItem[], plain: (text: string) => string): CompletionItem[] | null {
  return completeArgument(argumentPrefix, (previous) => {
    if (previous.length === 0) {
      return [
        ...VERBS.map(({ verb, label, description }) => ({ token: verb, label, description, continues: true })),
        ...items.map((item) => itemChoice(item, false, plain)),
      ];
    }
    if (previous.length !== 1) return null;
    const token = previous[0]!.toLowerCase();
    const verb = VERBS.find((candidate) => candidate.verb === (token === "comment" ? "follow-up" : token));
    if (verb === undefined) return null;
    return items.filter((item) => verb.applies(item)).map((item) => itemChoice(item, verb.continues, plain));
  });
}
